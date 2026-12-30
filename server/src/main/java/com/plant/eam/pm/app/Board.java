package com.plant.eam.pm.app;

import static com.plant.eam.pm.app.PmStore.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.schedule.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "按当前任职、动作权限、所属范围与实物逐条核验，后台仅处理已绑定来源")
public class Board {
    private final PmStore s;
    private final JdbcTemplate db;
    private final Plans plans;
    private final Procedures procedures;
    private final Standards standards;
    private final ShutdownBacklog backlog;
    private final OrderGeneration orders;
    private final GeneratedDueApi calendar;

    public Board(
            PmStore s,
            JdbcTemplate db,
            Plans plans,
            Procedures procedures,
            Standards standards,
            ShutdownBacklog backlog,
            OrderGeneration orders,
            GeneratedDueApi calendar) {
        this.s = s;
        this.db = db;
        this.plans = plans;
        this.procedures = procedures;
        this.standards = standards;
        this.backlog = backlog;
        this.orders = orders;
        this.calendar = calendar;
    }

    private String permission(String kind, boolean write) {
        String part =
                switch (kind) {
                    case "BACKLOG" -> "backlog";
                    case "PLAN", "PLAN_CHANGE", "ITEM", "CAPACITY" -> "plan";
                    case "PROC" -> "proc";
                    case "STANDARD", "APPLICATION" -> "std";
                    case "DUE", "PM_DEFERRAL" -> "due";
                    case "POINT", "OIL", "RECORD" -> "lube";
                    default -> throw bad();
                };
        if (!write) return part + ":view";
        return part
                + switch (part) {
                    case "plan" -> ":compile";
                    case "due" -> ":generate";
                    default -> ":edit";
                };
    }

    private boolean read(Row row) {
        if (!s.visible(row, false)) return false;
        if ("PROC".equals(row.kind())
                && !row.is("PUBLISHED")
                && !row.is("RETIRED")
                && !s.has(s.actor(), "proc:edit")
                && !s.has(s.actor(), "proc:publish")) return false;
        if ("DUE".equals(row.kind())) {
            boolean oil = s.body(row, Due.class).work() == null;
            if (!s.has(s.actor(), oil ? "lube:view" : "due:view")) return false;
        }
        return true;
    }

    public PmView view(Row row) {
        var actor = s.actor();
        if (!read(row)) throw absent();
        if (!"DUE".equals(row.kind())) s.require(permission(row.kind(), false));
        var actions = new ArrayList<String>();
        boolean write = s.visible(row, true) && s.has(actor, permission(row.kind(), true));
        switch (row.kind()) {
            case "PROC" -> {
                if (write && row.is("DRAFT")) actions.add("submit");
                if (write) actions.add("copy");
                if (row.is("PUBLISHED") && s.has(actor, "proc:publish") && s.visible(row, true)) {
                    actions.add("announce");
                    actions.add("retire");
                }
                if (row.is("PUBLISHED") || row.is("RETIRED")) actions.add("print");
            }
            case "STANDARD" -> {
                if (write && row.equipment() == null) actions.add("apply-to-equipments");
            }
            case "APPLICATION" -> {
                if (write && !row.is("REPLACED"))
                    actions.add(s.body(row, Application.class).manual() ? "resume" : "pause");
            }
            case "PLAN" -> {
                if (write && row.is("DRAFT")) actions.addAll(List.of("item", "submit"));
                if (write && row.is("RELEASED")) {
                    actions.add("change");
                    if (s.today().isAfter(row.end())) actions.add("close");
                }
                actions.add("demand");
            }
            case "ITEM" -> {
                var parent = s.get("PLAN", row.parent(), false);
                if (write && row.is("PENDING") && parent.is("RELEASED")) actions.add("generate");
                if (write && row.is("PENDING") && parent.is("DRAFT")) actions.add("edit");
            }
            case "BACKLOG" -> {
                if (write && row.is("PENDING")) {
                    actions.add("generate");
                    if (s.projectApplicant(actor)) actions.add("to-project");
                    if (!row.key().startsWith("DUE/")) actions.add("cancel");
                }
            }
            case "DUE" -> {
                var d = s.body(row, Due.class);
                if (write
                        && row.is("READY")
                        && d.request() == null
                        && s.raw("APPLICATION", row.parent(), false).is("ACTIVE"))
                    actions.add("generate");
                if (d.request() == null
                        && !d.statutory()
                        && d.anomaly() == null
                        && s.has(actor, "deferral:apply")
                        && s.visible(row, true)
                        && Set.of("READY", "OPEN", "GENERATED", "BACKLOG", "DEFERRED")
                                .contains(row.status())) {
                    if (!"LUBE_REFILL".equals(d.type())
                            && (!"LUBE_CHANGE".equals(d.type()) || !row.start().isAfter(s.today())))
                        actions.add("defer");
                    if (d.work() != null) actions.add("skip");
                }
            }
            default -> {}
        }
        var view = s.view(row, actions);
        if ("APPLICATION".equals(row.kind())) {
            var app = s.body(row, Application.class);
            if (app.rule() != null) {
                var rule = calendar.rule(app.rule());
                return new PmView(
                        row.kind(),
                        row.id(),
                        row.version(),
                        row.title(),
                        row.status(),
                        row.equipment(),
                        row.owner().unit(),
                        row.parent(),
                        row.original(),
                        rule.nextDueRuntime(),
                        rule.nextDueDate(),
                        null,
                        null,
                        null,
                        view.detail(),
                        actions);
            }
        }
        return view;
    }

    public PmBoard list(String kind, UUID parent) {
        var user = s.actor();
        if (!"DUE".equals(kind) || !s.has(user, "lube:view")) s.require(permission(kind, false));
        var result = s.rows(kind, parent).stream().filter(this::read).map(this::view).toList();
        var available = new ArrayList<String>();
        if (s.has(user, permission(kind, true))
                && Set.of("PROC", "STANDARD", "BACKLOG", "PLAN", "POINT", "OIL", "CAPACITY")
                        .contains(kind)) available.add("create");
        var warnings =
                "ITEM".equals(kind) && parent != null
                        ? plans.warnings(s.get("PLAN", parent, false))
                        : List.<String>of();
        if (!s.actor().equals(user)) throw denied();
        return new PmBoard(result, available, warnings);
    }

    public PmView detail(String kind, UUID id) {
        return view(s.get(kind, id, false));
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmHistory")
    public record History(
            int version,
            String status,
            String action,
            OffsetDateTime at,
            tools.jackson.databind.JsonNode detail) {}

    public List<History> history(String kind, UUID id) {
        detail(kind, id);
        return db.query(
                """
            select version,snapshot->>'status',action,at_time,snapshot->'body' from pm.history
            where kind=? and subject=? order by version
            """,
                (q, n) ->
                        new History(
                                q.getInt(1),
                                q.getString(2),
                                q.getString(3),
                                q.getObject(4, OffsetDateTime.class),
                                json.readTree(q.getString(5))),
                kind,
                id);
    }

    @org.springframework.beans.factory.annotation.Autowired private ObjectMapper json;

    public PmView act(String kind, UUID id, String action, PmAction cmd) {
        var row = s.get(kind, id, true);
        var current = view(row);
        expect(row.version() == cmd.version() && current.availableActions().contains(action));
        switch (action) {
            case "cancel" -> backlog.cancel(id, cmd.version(), cmd.reason());
            case "apply-to-equipments" -> {
                return view(standards.apply(id, cmd.target()));
            }
            case "pause", "resume" -> standards.pause(id, cmd.version(), "pause".equals(action));
            case "submit", "retire", "copy", "announce" -> {
                if ("PROC".equals(kind)) return view(procedures.act(id, action, cmd));
                plans.submit(id, cmd.version());
            }
            case "close" -> plans.close(id, cmd);
            case "generate" -> orders.issue(List.of(row), s.actor());
            default -> throw bad();
        }
        return detail(kind, id);
    }
}
