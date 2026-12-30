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
import com.plant.eam.moc.api.MocModel.*;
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
public class InterlockOrigin implements com.plant.eam.moc.spi.MocOrigin {
    private final ProfessionalStore s;
    private final ComplianceStore store;
    private final JdbcTemplate db;

    public InterlockOrigin(ProfessionalStore s, ComplianceStore store, JdbcTemplate db) {
        this.s = s;
        this.store = store;
        this.db = db;
    }

    public String type() {
        return "INTERLOCK";
    }

    public Original lock(UUID id, int version) {
        var f = s.get(id, true);
        if (!type().equals(f.plan.kind) || !s.may(type(), true) || !s.has("moc:moc:apply"))
            throw missing();
        expect(f.version == version && !f.pending);
        return db
                .query(
                        """
            select created_by,old_value,proposed,reason from specialty.setpoint_request
            where circuit=? and origin_version=? for share
            """,
                        (r, n) -> {
                            var author = r.getObject(1, UUID.class);
                            expect(
                                    author.equals(store.actor().id())
                                            && f.setting.equals(r.getString(2)));
                            var content = f.plan.code + " · " + f.setting + " → " + r.getString(3);
                            var draft =
                                    new MocDraft(
                                            f.plan.equipment,
                                            f.location,
                                            "INSTRUMENT",
                                            "联锁定值变更 " + f.plan.code,
                                            content,
                                            r.getString(4),
                                            false,
                                            false,
                                            null,
                                            false,
                                            f.plan.sis,
                                            List.of(new Affected(type(), id, content)));
                            return new Original(draft, author, f.owner, f.specialty, f.domain);
                        },
                        id,
                        version)
                .stream()
                .findFirst()
                .orElseThrow(ComplianceStore::missing);
    }
}
