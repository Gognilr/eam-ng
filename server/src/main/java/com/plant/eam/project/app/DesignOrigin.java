package com.plant.eam.project.app;

import static com.plant.eam.project.app.ProjectStore.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.moc.api.MocModel.MocDraft;
import com.plant.eam.moc.spi.MocOrigin;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class DesignOrigin implements MocOrigin {
    private final ProjectStore s;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public DesignOrigin(ProjectStore s, JdbcTemplate db, ObjectMapper json) {
        this.s = s;
        this.db = db;
        this.json = json;
    }

    public String type() {
        return "PRJ_CHANGE";
    }

    public Original lock(UUID id, int version) {
        var f =
                s.raw(
                        db.queryForObject(
                                "select project_id from project.change_order where id=? for update",
                                UUID.class,
                                id),
                        true);
        var c =
                f.changes.stream()
                        .filter(
                                x ->
                                        id.equals(x.id())
                                                && version == x.sourceVersion()
                                                && x.kind().equals("DESIGN")
                                                && x.moc() == null)
                        .findFirst()
                        .orElseThrow(ProjectStore::hidden);
        String content = c.note();
        var d =
                new MocDraft(
                        f.equipment,
                        f.location,
                        "EQUIPMENT",
                        f.title,
                        content,
                        f.necessity,
                        false,
                        false,
                        null,
                        false,
                        false,
                        List.of());
        return new Original(d, f.applicant, f.owner, f.specialty, f.domain);
    }
}
