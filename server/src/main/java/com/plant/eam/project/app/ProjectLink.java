package com.plant.eam.project.app;

import static com.plant.eam.project.app.ProjectStore.*;
import static com.plant.eam.project.domain.ProjectRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.lifecycle.spi.ProjectTransfer.*;
import com.plant.eam.maint.api.ProjectExecutionApi;
import com.plant.eam.moc.api.MocApi;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.*;
import com.plant.eam.project.api.*;
import com.plant.eam.project.api.ProjectModel.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProjectLink implements com.plant.eam.moc.spi.ImplementationSource {
    private final ProjectExecutionApi work;
    private final ProjectStore s;
    private final ObjectProvider<MocApi> changes;
    private final JdbcTemplate db;

    public ProjectLink(
            ProjectExecutionApi work,
            ProjectStore s,
            ObjectProvider<MocApi> changes,
            JdbcTemplate db) {
        this.work = work;
        this.s = s;
        this.changes = changes;
        this.db = db;
    }

    public String type() {
        return "PROJECT";
    }

    public Evidence lock(UUID id, boolean forLink) {
        var f = forLink ? s.get(id, false) : s.raw(id, true);
        if (forLink) expect(!Set.of("CANCELLED", "REJECTED", "CLOSED").contains(f.status));
        OffsetDateTime at =
                "CLOSED".equals(f.status)
                        ? db.queryForObject(
                                "select created_at from project.revision where doc_id=? and version=? and snapshot->>'status'='CLOSED'",
                                OffsetDateTime.class,
                                id,
                                f.version)
                        : null;
        return new Evidence(f.equipment, f.location, at);
    }
}
