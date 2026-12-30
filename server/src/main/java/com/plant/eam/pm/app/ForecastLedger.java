package com.plant.eam.pm.app;

import static com.plant.eam.pm.app.PmStore.*;

import com.plant.eam.audit.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.inspection.api.ConditionSeries.*;
import com.plant.eam.pm.domain.ForecastMath;
import com.plant.eam.pm.domain.ForecastMath.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "调度按冻结安装生成，交互访问按预警、设备及巡检原件逐项授权，配置只读汇总")
public class ForecastLedger {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final PmStore store;
    private final ForecastPeople people;
    private final AuditApi audit;

    public ForecastLedger(
            JdbcTemplate db,
            ObjectMapper json,
            PmStore store,
            ForecastPeople people,
            AuditApi audit) {
        this.db = db;
        this.json = json;
        this.store = store;
        this.people = people;
        this.audit = audit;
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "ForecastEvidence")
    public record Evidence(Trace trace, Estimate estimate, Settings settings, Instant evaluated) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ForecastWarning")
    public record Warning(
            UUID id,
            int version,
            String status,
            Evidence evidence,
            String resultType,
            UUID resultId,
            String reason,
            Instant updated) {}

    public static Owner owner(Trace trace) {
        return new Owner(
                trace.owner(),
                trace.specialty(),
                trace.domain(),
                trace.key().equipment(),
                trace.unitId());
    }

    private Warning map(java.sql.ResultSet r, int n) throws java.sql.SQLException {
        return new Warning(
                r.getObject("id", UUID.class),
                r.getInt("version"),
                r.getString("status"),
                json.readValue(r.getString("body"), Evidence.class),
                r.getString("result_doc_type"),
                r.getObject("result_doc_id", UUID.class),
                r.getString("reason"),
                r.getTimestamp("updated_at").toInstant());
    }

    public List<Warning> list(UUID equipment) {
        return db.query(
                """
                select * from pm.condition_forecast where (?::uuid is null or equipment_id=?)
                order by (status='OPEN') desc, predicted_date, id
                """,
                this::map,
                equipment,
                equipment);
    }

    public Warning get(UUID id, boolean write) {
        return db
                .query(
                        write
                                ? "select * from pm.condition_forecast where id=? for update"
                                : "select * from pm.condition_forecast where id=?",
                        this::map,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(PmStore::absent);
    }

    public List<Warning> history(UUID id) {
        return db.query(
                "select snapshot from pm.history where kind='FORECAST' and subject=? order by version desc",
                (r, n) -> json.readValue(r.getString(1), Warning.class),
                id);
    }

    private void record(UUID id, UUID actor, String action) {
        var row = get(id, false);
        expect(
                db.update(
                                """
                insert into pm.history(kind,subject,version,actor,at_time,action,snapshot)
                values('FORECAST',?,?,?,?,?,?::jsonb)
                """,
                                id,
                                row.version(),
                                actor,
                                store.now(),
                                action,
                                store.encode(row))
                        == 1);
        expect(
                audit.log(
                                new AuditCommand(
                                        "BUSINESS",
                                        "pm.forecast." + action,
                                        "pm",
                                        "PM_FORECAST",
                                        id,
                                        actor,
                                        null,
                                        "设备状态预测",
                                        Map.of("status", row.status(), "version", row.version())))
                        != null);
    }

    public void finish(
            Warning row,
            String status,
            String type,
            UUID result,
            String reason,
            UUID actor,
            String action) {
        expect(
                db.update(
                                """
                update pm.condition_forecast set updated_at=?,updated_by=?,version=version+1,status=?,
                result_doc_type=?,result_doc_id=?,reason=? where id=? and status='OPEN' and version=?
                """,
                                store.now(),
                                actor,
                                status,
                                type,
                                result,
                                reason,
                                row.id(),
                                row.version())
                        == 1);
        record(row.id(), actor, action);
    }

    public void refresh(Trace input, Settings config, Instant now) {
        var trace = ForecastMath.window(input, config, now);
        if (trace.samples().size() < config.minimum()) return;
        var key = trace.key();
        store.mutex("forecast/" + key.equipment() + "/" + key.item() + "/" + key.point());
        var previous =
                db
                        .query(
                                """
                select * from pm.condition_forecast where equipment_id=? and installation_id=? and check_item_id=?
                and point_code is not distinct from cast(? as text) and unit_code=?
                order by created_at desc,id desc limit 1 for update
                """,
                                this::map,
                                key.equipment(),
                                key.installation(),
                                key.item(),
                                key.point(),
                                key.unit())
                        .stream()
                        .findFirst()
                        .orElse(null);
        var last = trace.samples().getLast();
        var estimate = ForecastMath.predict(trace, config, now);
        if (previous != null) {
            var old = previous.evidence().trace();
            if (previous.evidence().evaluated().isAfter(now)) return;
            if (!"OPEN".equals(previous.status())) {
                if (!last.at().isAfter(old.samples().getLast().at())) return;
                previous = null;
            } else if (!old.key().equals(key) || !owner(trace).equals(owner(old))) {
                finish(previous, "RESOLVED", null, null, "检查项版本或归属已变化", null, "supersede");
                previous = null;
            } else if (previous.evidence().settings().equals(config) && old.equals(trace)) return;
        }
        if (estimate.isEmpty()) {
            if (previous != null) {
                var old = previous.evidence();
                boolean high = "HIGH".equals(old.estimate().side());
                int compared = last.value().compareTo(old.estimate().limit());
                if (high ? compared < 0 : compared > 0) {
                    var evidence = new Evidence(trace, null, config, now);
                    expect(
                            db.update(
                                            "update pm.condition_forecast set body=?::jsonb where id=? and version=?",
                                            store.encode(evidence),
                                            previous.id(),
                                            previous.version())
                                    == 1);
                    finish(previous, "RESOLVED", null, null, "后续测量已不满足预测预警条件", null, "resolve");
                }
            }
            return;
        }
        var fit = estimate.get();
        var body = store.encode(new Evidence(trace, fit, config, now));
        var date = fit.crossing().atZone(ZONE).toLocalDate();
        var at = now.atOffset(ZoneOffset.UTC);
        if (previous == null) {
            var id =
                    db.queryForObject(
                            """
                    insert into pm.condition_forecast(created_at,updated_at,equipment_id,installation_id,owner_org_id,
                    specialty_code,domain_code,check_item_id,item_code,point_code,unit_code,sample_count,slope_per_day,
                    consistency_pct,last_value,alarm_limit,predicted_date,status,body)
                    values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'OPEN',?::jsonb) returning id
                    """,
                            UUID.class,
                            at,
                            at,
                            key.equipment(),
                            key.installation(),
                            trace.owner(),
                            trace.specialty(),
                            trace.domain(),
                            key.item(),
                            key.code(),
                            key.point(),
                            key.unit(),
                            trace.samples().size(),
                            fit.slope(),
                            fit.consistency(),
                            last.value(),
                            fit.limit(),
                            date,
                            body);
            record(id, null, "raised");
            people.notifyRaised(id, trace);
        } else {
            expect(
                    db.update(
                                    """
                    update pm.condition_forecast set version=version+1,updated_at=?,updated_by=null,sample_count=?,
                    slope_per_day=?,consistency_pct=?,last_value=?,alarm_limit=?,predicted_date=?,body=?::jsonb
                    where id=? and version=? and status='OPEN'
                    """,
                                    at,
                                    trace.samples().size(),
                                    fit.slope(),
                                    fit.consistency(),
                                    last.value(),
                                    fit.limit(),
                                    date,
                                    body,
                                    previous.id(),
                                    previous.version())
                            == 1);
            record(previous.id(), null, "update");
        }
    }
}
