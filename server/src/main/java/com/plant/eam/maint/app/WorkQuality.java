package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.maint.spi.QualityPlanSource;
import com.plant.eam.maint.spi.QualityPlanSource.*;
import com.plant.eam.maint.spi.WorkEvidence.*;
import com.plant.eam.maint.spi.WorkFactSource.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class WorkQuality {
    public record QualityItem(
            UUID id,
            String kind,
            String title,
            boolean measured,
            String result,
            String measurement,
            UUID evidence,
            boolean recordable) {}

    private final List<QualityPlanSource> sources;
    private final CompletionRecords rounds;
    private final JdbcTemplate db;
    private final Clock clock;
    private final tools.jackson.databind.ObjectMapper json;

    WorkQuality(
            List<QualityPlanSource> sources,
            CompletionRecords rounds,
            JdbcTemplate db,
            Clock clock,
            tools.jackson.databind.ObjectMapper json) {
        this.json = json;
        this.sources = sources;
        this.rounds = rounds;
        this.db = db;
        this.clock = clock;
    }

    private boolean valid(Reference ref) {
        return ref != null
                && ref.id() != null
                && ref.validFrom() != null
                && ref.validUntil() != null
                && !clock.instant().isBefore(ref.validFrom())
                && clock.instant().isBefore(ref.validUntil());
    }

    private Optional<Plan> plan(UUID order, UUID equipment, int version) {
        if (sources.size() != 1) return Optional.empty();
        var round = rounds.round(order, version);
        return sources.getFirst()
                .current(order, equipment, round)
                .filter(
                        p ->
                                order.equals(p.order())
                                        && equipment.equals(p.equipment())
                                        && round.equals(p.round())
                                        && valid(p.reference())
                                        && p.points() != null
                                        && p.points().stream()
                                                .allMatch(
                                                        point ->
                                                                point != null
                                                                        && point.id() != null
                                                                        && !blank(point.title())
                                                                        && point.kind() != null
                                                                        && Set.of("H", "W", "R")
                                                                                .contains(
                                                                                        point
                                                                                                .kind()))
                                        && p.points().stream().map(Point::id).distinct().count()
                                                == p.points().size());
    }

    private Optional<Decision> signed(Plan plan, Point point) {
        return sources.getFirst()
                .verified(plan, point)
                .filter(
                        d ->
                                d.actor() != null
                                        && valid(d.reference())
                                        && (!point.measurementRequired() || !blank(d.measurement()))
                                        && ("H".equals(point.kind())
                                                ? "PASSED".equals(d.result())
                                                        || "FAILED".equals(d.result())
                                                : "WITNESSED".equals(d.result())));
    }

    Optional<Fact> read(Check c) {
        return plan(c.order(), c.equipment(), c.version())
                .map(
                        p -> {
                            var points = new ArrayList<HoldPoint>();
                            var results = new ArrayList<HoldResult>();
                            for (var pt : p.points())
                                if ("H".equals(pt.kind())) {
                                    points.add(new HoldPoint(pt.id(), pt.measurementRequired()));
                                    signed(p, pt)
                                            .ifPresent(
                                                    d ->
                                                            results.add(
                                                                    new HoldResult(
                                                                            pt.id(),
                                                                            p.round(),
                                                                            d.result(),
                                                                            d.measurement(),
                                                                            d.reference())));
                                }
                            return new Fact(
                                    Kind.QUALITY,
                                    c,
                                    p.reference(),
                                    new Quality(p.round(), points, results));
                        });
    }

    void freeze(State s, UUID completion, Proof proof) {
        if (sources.isEmpty()
                || sources.size() == 1
                        && sources.getFirst() instanceof MaintenanceQuality
                        && !Set.of("PM", "PLANNED", "PROJECT").contains(s.type())) return;
        var plan = plan(s.id(), s.device(), s.version()).orElseThrow(() -> missing("本轮质量清单"));
        if (!plan.reference().equals(proof.sources().get("QUALITY"))) throw stale();
        var rows = items(s);
        if (rows.size() != plan.points().size()) throw stale();
        for (int i = 0; i < rows.size(); i++) {
            var item = rows.get(i);
            if (!item.id().equals(plan.points().get(i).id())) throw stale();
            if ("H".equals(item.kind())) {
                var ref = proof.sources().get("QUALITY." + item.id());
                if (ref == null
                        || !ref.id().equals(item.evidence())
                        || !"PASSED".equals(item.result())) throw stale();
            }
        }
        db.update(
                """
                insert into maint.wo_completion_quality(completion_id,round_id,plan_id,snapshot) values(?,?,?,?::jsonb)
                """,
                completion,
                plan.round(),
                plan.reference().id(),
                json.writeValueAsString(rows));
    }

    List<QualityItem> items(State state) {
        if (!"IN_PROGRESS".equals(state.status())) {
            var snapshots =
                    db.query(
                            """
                    select q.snapshot::text from maint.wo_completion_quality q join maint.wo_execution e on e.id=q.completion_id
                    where e.wo_id=? and e.version<=? order by e.version desc limit 1
                    """,
                            (r, n) ->
                                    Arrays.asList(
                                            json.readValue(r.getString(1), QualityItem[].class)),
                            state.id(),
                            state.version());
            if (!snapshots.isEmpty()) return snapshots.getFirst();
            return db.query(
                    """
                    select id,details->>'kind',details->>'title',details->>'result',details->>'measurement'
                    from maint.wo_action where wo_id=? and action='qc' order by version
                    """,
                    (r, n) ->
                            new QualityItem(
                                    r.getObject(1, UUID.class),
                                    r.getString(2),
                                    r.getString(3),
                                    false,
                                    r.getString(4),
                                    r.getString(5),
                                    r.getObject(1, UUID.class),
                                    false),
                    state.id());
        }
        var plan = plan(state.id(), state.device(), state.version()).orElse(null);
        if (plan == null) return List.of();
        var result = new ArrayList<QualityItem>();
        boolean unlocked = true;
        for (var pt : plan.points()) {
            var signed = "R".equals(pt.kind()) ? null : signed(plan, pt).orElse(null);
            var recorded =
                    db.query(
                            """
                    select id,details->>'result',details->>'measurement' from maint.wo_action
                    where wo_id=? and action='qc' and details->>'step'=? and details->>'round'=? and details->>'plan'=?
                    order by version desc limit 1
                    """,
                            (r, n) ->
                                    new QualityItem(
                                            pt.id(),
                                            pt.kind(),
                                            pt.title(),
                                            pt.measurementRequired(),
                                            r.getString(2),
                                            r.getString(3),
                                            r.getObject(1, UUID.class),
                                            false),
                            state.id(),
                            pt.id().toString(),
                            plan.round().toString(),
                            plan.reference().id().toString());
            if (signed != null)
                result.add(
                        new QualityItem(
                                pt.id(),
                                pt.kind(),
                                pt.title(),
                                pt.measurementRequired(),
                                signed.result(),
                                signed.measurement(),
                                signed.reference().id(),
                                false));
            else if (!recorded.isEmpty()) result.add(recorded.getFirst());
            else
                result.add(
                        new QualityItem(
                                pt.id(),
                                pt.kind(),
                                pt.title(),
                                pt.measurementRequired(),
                                null,
                                null,
                                null,
                                unlocked && !"H".equals(pt.kind())));
            if ("H".equals(pt.kind()) && (signed == null || !"PASSED".equals(signed.result())))
                unlocked = false;
        }
        return result;
    }

    Map<String, Object> record(State state, UUID id, String text) {
        var plan =
                plan(state.id(), state.device(), state.version())
                        .orElseThrow(WorkOrderService::absent);
        var pt =
                items(state).stream()
                        .filter(i -> i.id().equals(id) && i.recordable())
                        .findFirst()
                        .orElseThrow(WorkOrderService::absent);
        if (blank(text)) throw bad();
        return Map.of(
                "step",
                id,
                "round",
                plan.round(),
                "plan",
                plan.reference().id(),
                "title",
                pt.title(),
                "kind",
                pt.kind(),
                "result",
                "W".equals(pt.kind()) ? "ABSENT" : "RECORDED",
                "measurement",
                text.strip());
    }
}
