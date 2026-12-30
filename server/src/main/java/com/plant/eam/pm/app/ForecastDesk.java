package com.plant.eam.pm.app;

import static com.plant.eam.pm.app.PmStore.*;

import com.plant.eam.asset.api.AssetReferenceLockApi;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.inspection.api.ConditionSeries;
import com.plant.eam.inspection.api.ConditionSeries.*;
import com.plant.eam.maint.api.MaintenanceOrderApi;
import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.pm.app.ForecastLedger.Warning;
import com.plant.eam.pm.domain.ForecastMath;
import com.plant.eam.pm.domain.ForecastMath.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "调度按冻结安装生成，交互访问按预警、设备及巡检原件逐项授权，配置只读汇总")
public class ForecastDesk {
    private final PmStore store;
    private final ForecastAccess access;
    private final ForecastLedger ledger;
    private final ConditionSeries source;
    private final FeatureFlagApi flags;
    private final ForecastValidation validation;
    private final ShutdownBacklog backlog;
    private final OrderGeneration generation;
    private final Procedures procedures;
    private final MaintenanceOrderApi orders;
    private final AssetReferenceLockApi assets;
    private final DataScopeChecker scope;
    private final PermissionApi rights;
    private final JdbcTemplate db;

    public ForecastDesk(
            PmStore store,
            ForecastAccess access,
            ForecastLedger ledger,
            ConditionSeries source,
            FeatureFlagApi flags,
            ForecastValidation validation,
            ShutdownBacklog backlog,
            OrderGeneration generation,
            Procedures procedures,
            MaintenanceOrderApi orders,
            AssetReferenceLockApi assets,
            DataScopeChecker scope,
            PermissionApi rights,
            JdbcTemplate db) {
        this.store = store;
        this.access = access;
        this.ledger = ledger;
        this.source = source;
        this.flags = flags;
        this.validation = validation;
        this.backlog = backlog;
        this.generation = generation;
        this.procedures = procedures;
        this.orders = orders;
        this.assets = assets;
        this.scope = scope;
        this.rights = rights;
        this.db = db;
    }

    public record ForecastPage(boolean enabled, List<Warning> rows) {}

    public record ForecastDetail(
            Warning current,
            List<Warning> history,
            boolean enabled,
            List<String> availableActions) {}

    public record ForecastCommand(
            @NotNull UUID operation,
            @NotNull @Min(0) Integer version,
            @Size(max = 500) String reason,
            @Valid Work work,
            @Size(max = 40) String priority) {}

    private Warning authorized(Warning row) {
        var actor = store.require("forecast:view");
        if (!access.visible(row.id(), row.evidence().trace(), false)) throw absent();
        if (row.resultId() == null) return row;
        boolean order = "WO".equals(row.resultType());
        if (rights.has(actor, order ? "maint:wo:view" : "pm:backlog:view")
                && scope.canRead(row.resultType(), row.resultId())) return row;
        return new Warning(
                row.id(),
                row.version(),
                row.status(),
                row.evidence(),
                row.resultType(),
                null,
                row.reason(),
                row.updated());
    }

    public ForecastPage list(UUID equipment) {
        UUID actor = store.require("forecast:view");
        if (equipment != null) scope.requireRead("EQUIPMENT", equipment);
        var items =
                ledger.list(equipment).stream()
                        .filter(r -> access.visible(r.id(), r.evidence().trace(), false))
                        .map(this::authorized)
                        .toList();
        if (!actor.equals(store.require("forecast:view"))) throw denied();
        return new ForecastPage(flags.enabled(ForecastValidation.FLAG), items);
    }

    private boolean current(Warning row) {
        var evidence = row.evidence();
        var now = store.now().toInstant();
        var settings = validation.settings();
        if (evidence.estimate() == null
                || !evidence.estimate().crossing().isAfter(now)
                || !settings.equals(evidence.settings())) return false;
        var trace = evidence.trace();
        var from = evidence.evaluated().minus(Duration.ofDays(settings.window()));
        return source.series(trace.key().equipment(), from, now).stream()
                .anyMatch(
                        t -> t.equals(trace) && ForecastMath.predict(t, settings, now).isPresent());
    }

    public ForecastDetail detail(UUID id) {
        var actor = store.require("forecast:view");
        var row = authorized(ledger.get(id, false));
        var history =
                ledger.history(id).stream()
                        .filter(v -> access.visible(id, v.evidence().trace(), false))
                        .map(this::authorized)
                        .toList();
        boolean enabled = flags.enabled(ForecastValidation.FLAG);
        var actions =
                enabled && "OPEN".equals(row.status()) && validation.active()
                        ? access.actions(id, row.evidence().trace())
                        : List.<String>of();
        if (!actions.isEmpty() && !current(row))
            actions = actions.stream().filter("dismiss"::equals).toList();
        if (!actor.equals(store.require("forecast:view"))) throw denied();
        expect(row.version() == authorized(ledger.get(id, false)).version());
        return new ForecastDetail(row, history, enabled, actions);
    }

    public ForecastDetail handle(UUID id, String action, ForecastCommand command) {
        var actor = store.require("forecast:handle");
        var enabled = validation.active();
        store.mutex("forecast-operation/" + command.operation());
        var row = authorized(ledger.get(id, true));
        var trace = row.evidence().trace();
        if (!access.visible(id, trace, true)) throw absent();
        if (!access.actions(id, trace).contains(action)) throw denied();
        var request = store.encode(Map.of("action", action, "command", command));
        var receipts =
                db.queryForList(
                        """
                select actor=? and subject=? and kind='FORECAST' and request=?::jsonb from pm.receipt where op_id=?
                """,
                        Boolean.class,
                        actor,
                        id,
                        request,
                        command.operation());
        if (!receipts.isEmpty()) {
            expect(receipts.equals(List.of(true)));
            return detail(id);
        }
        ForecastAccess.checkAction(
                action,
                enabled && "OPEN".equals(row.status()),
                row.version(),
                command.version(),
                command.reason());
        if (!"dismiss".equals(action)) expect(current(row));
        String type = null, reason = null;
        UUID target = null;
        if ("dismiss".equals(action)) {
            check(command.work() == null && command.priority() == null);
            reason = command.reason().strip();
        } else {
            var work = command.work();
            check(
                    work != null
                            && Set.of("MAJOR", "MEDIUM", "MINOR", "ITEM").contains(work.level()));
            var equipment = assets.lockEquipment(trace.key().equipment());
            expect(of(equipment).equals(ForecastLedger.owner(trace)));
            if ("order".equals(action)) {
                check(work.stop() == null);
                var proc =
                        procedures.forOrder(actor, equipment.classId(), work.level()).orElse(null);
                var task = generation.task(id, work, proc);
                type = "WO";
                target =
                        orders.createAndSubmit(
                                        new MaintenanceOrderApi.Order(
                                                command.operation(),
                                                actor,
                                                equipment.id(),
                                                "PM",
                                                List.of(task),
                                                null,
                                                null,
                                                null))
                                .id();
                scope.requireRead(type, target);
            } else {
                check(
                        work.stop() != null
                                && command.priority() != null
                                && !command.priority().isBlank());
                var cmd = new Backlog(equipment.id(), work, command.priority().strip());
                var item = backlog.insert("PREDICTIVE", id, cmd, of(equipment), actor);
                store.guard(item, true);
                store.guard(item, false);
                type = "PM_BACKLOG";
                target = item.id();
            }
            expect(target != null);
        }
        ledger.finish(
                row,
                target == null ? "DISMISSED" : "CONVERTED",
                type,
                target,
                reason,
                actor,
                action);
        expect(
                db.update(
                                """
                insert into pm.receipt(op_id,actor,subject,kind,request,created_at)
                values(?,?,?,'FORECAST',?::jsonb,?)
                """,
                                command.operation(),
                                actor,
                                id,
                                request,
                                store.now())
                        == 1);
        var result = detail(id);
        if (!actor.equals(store.require("forecast:handle"))
                || !access.actions(id, trace).contains(action)) throw denied();
        if (!"dismiss".equals(action)) expect(current(row));
        expect(Objects.equals(result.current().resultId(), target));
        return result;
    }

    public Warning reference(UUID id) {
        var actor = store.actor();
        if (!store.has(actor, "forecast:view") || !rights.has(actor, "inspection:record:view"))
            return null;
        var row = ledger.get(id, false);
        return access.visible(id, row.evidence().trace(), false) ? authorized(row) : null;
    }
}
