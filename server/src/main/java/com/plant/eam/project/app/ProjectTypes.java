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
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.project.api.ProjectModel.*;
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
public class ProjectTypes implements org.springframework.boot.ApplicationRunner {
    private static final int TYPE_NAME_LENGTH = 100;
    private static final int NUMBERING_CODE_LENGTH = 64;

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ProjectStore s;

    public ProjectTypes(JdbcTemplate db, ObjectMapper json, ProjectStore s) {
        this.db = db;
        this.json = json;
        this.s = s;
    }

    public void run(org.springframework.boot.ApplicationArguments args) throws Exception {
        try (var in =
                new org.springframework.core.io.ClassPathResource(
                                "db/seed/default/project/types.json")
                        .getInputStream()) {
            for (var row : json.readTree(in)) {
                var settings = json.treeToValue(row.path("content"), ProjectType.class);
                db.update(
                        "insert into project.project_type(created_at,updated_at,code,settings) values(?,?,?,?::jsonb) on conflict(code) do nothing",
                        s.now(),
                        s.now(),
                        settings.code(),
                        s.encode(settings));
            }
        }
    }

    public List<ProjectType> types() {
        s.require("project:view");
        return db.query(
                "select settings from project.project_type order by code",
                (r, n) -> json.readValue(r.getString(1), ProjectType.class));
    }

    ProjectType requireType(String code) {
        return db
                .query(
                        "select settings from project.project_type where code=? for share",
                        (r, n) -> json.readValue(r.getString(1), ProjectType.class),
                        code)
                .stream()
                .filter(ProjectType::enabled)
                .findFirst()
                .orElseThrow(ProjectStore::hidden);
    }

    public List<ProjectType> configure(ProjectType t) {
        var u = s.require("config:edit");
        check(u.deviceId() == null);
        check(
                text(t.code()).matches("[A-Z][A-Z0-9_]{0,39}")
                        && text(t.name()).length() <= TYPE_NAME_LENGTH
                        && text(t.numbering()).length() <= NUMBERING_CODE_LENGTH);
        var stages = t.stages();
        check(
                stages != null
                        && stages.equals(STAGES.stream().filter(stages::contains).toList())
                        && stages.containsAll(
                                List.of(
                                        "APPLY",
                                        "APPROVAL",
                                        "PREPARE",
                                        "EXECUTE",
                                        "FINAL_ACCEPT",
                                        "HANDOVER"))
                        && (!t.needsMoc() && !t.designApproval() || stages.contains("DESIGN"))
                        && (!t.turnaround() || t.needsPssr() && "GANTT".equals(t.progress()))
                        && (!Set.of("TURNAROUND", "NEW_INSTALL", "TECH_REFORM").contains(t.code())
                                || t.needsPssr())
                        && (!"TURNAROUND".equals(t.code()) || t.turnaround())
                        && Set.of("GANTT", "MILESTONE").contains(text(t.progress()))
                        && t.fields() != null
                        && t.requiredDocs() != null);
        var updated =
                new ProjectType(
                        t.code(),
                        t.name(),
                        t.version() + 1,
                        t.enabled(),
                        stages,
                        t.needsMoc(),
                        t.needsPssr(),
                        t.turnaround(),
                        t.designApproval(),
                        t.progress(),
                        t.numbering(),
                        t.fields(),
                        t.requiredDocs(),
                        t.pssrTemplate());
        UUID id =
                t.version() == -1
                        ? db
                                .query(
                                        "insert into project.project_type(created_at,created_by,updated_at,updated_by,code,settings) values(?,?,?,?,?,?::jsonb) on conflict do nothing returning id",
                                        (r, n) -> r.getObject(1, UUID.class),
                                        s.now(),
                                        u.id(),
                                        s.now(),
                                        u.id(),
                                        t.code(),
                                        s.encode(updated))
                                .stream()
                                .findFirst()
                                .orElseThrow(ProjectStore::conflict)
                        : db
                                .query(
                                        "update project.project_type set updated_at=?,updated_by=?,version=version+1,settings=?::jsonb where version=? and code=? returning id",
                                        (r, n) -> r.getObject(1, UUID.class),
                                        s.now(),
                                        u.id(),
                                        s.encode(updated),
                                        t.version(),
                                        t.code())
                                .stream()
                                .findFirst()
                                .orElseThrow(ProjectStore::conflict);
        s.trace(id, "configure", u.id());
        return types();
    }
}
