package com.plant.eam.specialty.app;

import static com.plant.eam.specialty.app.ComplianceStore.*;
import static com.plant.eam.specialty.domain.ProfessionalRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.ProfessionalModel.*;
import com.plant.eam.specialty.spi.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProfessionalReminders {
    private final ProfessionalStore s;
    private final ComplianceStore store;
    private final JdbcTemplate db;

    public ProfessionalReminders(ProfessionalStore s, ComplianceStore store, JdbcTemplate db) {
        this.s = s;
        this.store = store;
        this.db = db;
    }

    public void scan() {
        var day = store.today();
        var pending =
                db.queryForList(
                        """
            select id from specialty.professional where status not in ('RETURNED','RETIRED','CLOSED')
            and (due_date<=? or kind in ('LDAR','RAD'))
            """,
                        UUID.class,
                        day);
        for (var id : pending) {
            var f = s.raw(id, false);
            if (f.due != null && !day.isBefore(f.due)) send(f, "specialty.record.due");
            if (f.firstDue != null
                    && f.repaired == null
                    && (f.firstRepair == null && day.isAfter(f.firstDue)
                            || day.isAfter(f.finalDue))) send(f, "specialty.ldar.repair-overdue");
            if ("RAD".equals(f.plan.kind)
                    && (f.licenseUntil != null && !day.isBefore(f.licenseUntil)
                            || Boolean.TRUE.equals(
                                    db.queryForObject(
                                            """
                select exists(select 1 from (
                   select distinct on (input->>'person') input from specialty.professional_entry
                   where doc_id=? and action='dose' order by input->>'person',version desc
                ) d where (input->>'expires')::date<=?)
                """,
                                            Boolean.class,
                                            id,
                                            day)))) send(f, "specialty.rad.license-expiring");
        }
    }

    private void send(SpecFile f, String topic) {
        if (db.update(
                        "insert into specialty.professional_notice values(?,?,?) on conflict do nothing",
                        f.id,
                        store.today(),
                        topic)
                == 1) s.notify(f, topic);
    }
}
