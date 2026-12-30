package com.plant.eam.pm.app;

import static com.plant.eam.pm.app.PmStore.*;

import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.inspection.api.ConditionSeries;
import com.plant.eam.inspection.api.ConditionSeries.*;
import com.plant.eam.pm.domain.ForecastMath;
import com.plant.eam.pm.domain.ForecastMath.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "调度按冻结安装生成，交互访问按预警、设备及巡检原件逐项授权，配置只读汇总")
public class ForecastValidation implements FlagRequirement {
    private static final int REASON_LENGTH = 500;

    private final JdbcTemplate db;
    private final PmStore store;
    private final ConditionSeries source;
    private final FeatureFlagApi flags;
    private final SwitchAccess access;
    private final AuditApi audit;
    private final PermissionApi rights;

    public ForecastValidation(
            JdbcTemplate db,
            PmStore store,
            ConditionSeries source,
            FeatureFlagApi flags,
            SwitchAccess access,
            AuditApi audit,
            PermissionApi rights) {
        this.db = db;
        this.store = store;
        this.source = source;
        this.flags = flags;
        this.access = access;
        this.audit = audit;
        this.rights = rights;
    }

    public static final String FLAG = "pm.condition-forecast";
    private static final String EDIT = "sys:config:edit";

    @io.swagger.v3.oas.annotations.media.Schema(name = "ForecastBacktest")
    public record Backtest(
            long version,
            Settings settings,
            int groups,
            int hits,
            Score robust,
            Score simple,
            Instant firstSplit,
            Instant lastEnd,
            String fingerprint,
            List<String> availableActions) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ForecastConfirm")
    public record Confirm(long version, String fingerprint, String reason) {}

    public String code() {
        return FLAG;
    }

    public Settings settings() {
        return new Settings(
                store.parameter("predict.window-days"),
                store.parameter("predict.min-points"),
                store.parameter("predict.lead-days"));
    }

    private UUID manager() {
        var actor = access.require(EDIT);
        if (!actor.equals(store.actor())
                || !rights.has(actor, "inspection:record:view")
                || !rights.has(actor, "asset:equipment:view")) throw denied();
        return actor;
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public Backtest preview() {
        var actor = manager();
        long version = flags.lockVersion(FLAG);
        expect(!flags.enabled(FLAG));
        var config = settings();
        var end = store.now().toInstant();
        var from =
                end.atZone(ZONE)
                        .minusMonths(3)
                        .minusDays(config.window())
                        .minusDays(config.lead())
                        .toInstant();
        int count = 0, hits = 0, fp = 0, fn = 0, baseFp = 0, baseFn = 0;
        Instant first = null, last = null;
        var digest = digest();
        digest.update(store.encode(config).getBytes(StandardCharsets.UTF_8));
        for (var equipment : source.equipment(from, end)) {
            for (var trace : source.series(equipment, from, end)) {
                if (!source.visible(trace)) continue;
                var result = ForecastMath.trial(trace, config);
                if (result.isEmpty()
                        || ForecastMath.window(trace, config, end).samples().size()
                                < config.minimum()) continue;
                var trial = result.get();
                digest.update(store.encode(trace).getBytes(StandardCharsets.UTF_8));
                count++;
                hits += trial.hits();
                fp += trial.robust().falseAlarms();
                fn += trial.robust().missed();
                baseFp += trial.simple().falseAlarms();
                baseFn += trial.simple().missed();
                if (first == null || trial.split().isBefore(first)) first = trial.split();
                if (last == null || trial.end().isAfter(last)) last = trial.end();
            }
        }
        if (!actor.equals(manager())) throw denied();
        return new Backtest(
                version,
                config,
                count,
                hits,
                new Score(fp, fn),
                new Score(baseFp, baseFn),
                first,
                last,
                HexFormat.of().formatHex(digest.digest()),
                count > 0 && hits > 0 ? List.of("confirm") : List.of());
    }

    public Backtest confirm(Confirm command) {
        var actor = manager();
        check(
                command.reason() != null
                        && !command.reason().isBlank()
                        && command.reason().length() <= REASON_LENGTH);
        var report = preview();
        expect(
                report.availableActions().contains("confirm")
                        && command.version() == report.version()
                        && report.fingerprint().equals(command.fingerprint()));
        var now = store.now();
        var id =
                db.queryForObject(
                        """
                insert into pm.forecast_validation(created_at,created_by,updated_at,updated_by,flag_version,evidence,reason)
                values(?,?,?,?,?,?::jsonb,?) on conflict(flag_version) do update
                set updated_at=excluded.updated_at,updated_by=excluded.updated_by,version=pm.forecast_validation.version+1,
                reason=excluded.reason,evidence=excluded.evidence returning id
                """,
                        UUID.class,
                        now,
                        actor,
                        now,
                        actor,
                        report.version(),
                        store.encode(report),
                        command.reason().strip());
        expect(
                audit.log(
                                new AuditCommand(
                                        "BUSINESS",
                                        "pm.forecast.validate",
                                        "pm",
                                        null,
                                        id,
                                        actor,
                                        null,
                                        "复核状态预测回测",
                                        Map.of("report", report, "reason", command.reason())))
                        != null);
        if (!actor.equals(manager())) throw denied();
        return report;
    }

    public String blocked(long version, boolean enabling) {
        var actor = access.require(EDIT);
        if (!rights.has(actor, "inspection:record:view")
                || !rights.has(actor, "asset:equipment:view")) return "须有设备及巡检记录查看权限才能核实回测";
        var evidence =
                db.queryForList(
                        "select evidence->>'fingerprint' from pm.forecast_validation where flag_version=?",
                        String.class,
                        version);
        if (evidence.isEmpty()) return "请先核实三个月以上的有效历史和回测结果";
        if (enabling) {
            var current = preview();
            if (!current.availableActions().contains("confirm")
                    || !current.fingerprint().equals(evidence.getFirst())) return "回测依据已变化，请重新核实";
        }
        return null;
    }

    public boolean active() {
        long version = flags.enabledVersion(FLAG);
        if (version <= 0) return false;
        return Boolean.TRUE.equals(
                db.queryForObject(
                        """
                select exists(select 1 from pm.forecast_validation where flag_version=?
                    and (evidence->>'groups')::integer>0 and (evidence->>'hits')::integer>0 and evidence->'settings'=?::jsonb)
                """,
                        Boolean.class,
                        version - 1,
                        store.encode(settings())));
    }
}
