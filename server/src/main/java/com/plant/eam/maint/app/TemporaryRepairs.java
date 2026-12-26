package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.NumberingApi;
import com.plant.eam.rule.api.RuleEngine;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Q-598、Q-660。首次完工原件标识临时处理，后续办理以原件号显式沿用。 */
@Component
public class TemporaryRepairs {
    public record TemporaryCompletion(
            @NotNull @PositiveOrZero Integer version,
            @NotNull @Valid RepairRecord record,
            @NotNull Boolean newFact,
            UUID factId) {}

    public record FollowUpLink(
            UUID factId,
            UUID orderId,
            String docNo,
            int version,
            boolean parent,
            String part,
            String measure) {}

    private final JdbcTemplate db;
    private final DataScopeChecker access;
    private final NumberingApi numbers;
    private final RuleEngine rules;
    private final ObjectMapper json;

    TemporaryRepairs(
            JdbcTemplate db,
            DataScopeChecker access,
            NumberingApi numbers,
            RuleEngine rules,
            ObjectMapper json) {
        this.db = db;
        this.access = access;
        this.numbers = numbers;
        this.rules = rules;
        this.json = json;
    }

    private record Config(String type, String priority, String numbering) {}

    private Optional<Config> config(State r) {
        return db
                .query(
                        """
 select t.code,t.default_priority,t.number_rule_code from maint.wo_type s join maint.wo_type t on s.follow_up_type_code=t.code
 where s.code=? and s.enabled and t.enabled and not t.failure_counted for share of s,t
 """,
                        (rs, n) -> new Config(rs.getString(1), rs.getString(2), rs.getString(3)),
                        r.type())
                .stream()
                .findFirst();
    }

    boolean configured(State r) {
        return config(r).isPresent();
    }

    List<FollowUpLink> links(State r) {
        access.requireRead("WO", r.id());
        var pairs =
                db.query(
                        """
 select x.id,c.id,p.id,x.command->'record'->>'part',x.command->'record'->>'measure'
 from maint.work_order c join maint.work_order p on p.id=c.follow_up_of_wo_id
 join maint.wo_execution x on x.id=c.temporary_fact_id and x.wo_id=p.id and x.action='complete'
 where (p.id=? or c.id=?) and p.equipment_id=c.equipment_id and p.installation_id=c.installation_id
 order by x.version,c.id
 """,
                        (rs, n) ->
                                new Pair(
                                        rs.getObject(1, UUID.class),
                                        rs.getObject(2, UUID.class),
                                        rs.getObject(3, UUID.class),
                                        rs.getString(4),
                                        rs.getString(5)),
                        r.id(),
                        r.id());
        var result = new ArrayList<FollowUpLink>();
        for (var pair : pairs) {
            boolean parent = pair.child.equals(r.id());
            UUID id = parent ? pair.origin : pair.child;
            if (!access.canRead("WO", id)) continue;
            var link =
                    db.queryForObject(
                            "select doc_no,version from maint.work_order where id=? and equipment_id=? and location_id=? for share",
                            (rs, n) ->
                                    new FollowUpLink(
                                            pair.fact,
                                            id,
                                            rs.getString(1),
                                            rs.getInt(2),
                                            parent,
                                            pair.part,
                                            pair.measure),
                            id,
                            r.device(),
                            r.place());
            access.requireRead("WO", id);
            result.add(link);
        }
        return List.copyOf(result);
    }

    private record Pair(UUID fact, UUID child, UUID origin, String part, String measure) {}

    record Issued(UUID order, UUID fact) {}

    Optional<Issued> attach(
            State r, UserPrincipal user, TemporaryCompletion input, OffsetDateTime now) {
        access.requireWrite("WO", r.id());
        var completion =
                db.queryForObject(
                        "select id from maint.wo_execution where wo_id=? and version=? and action='complete' and command->'record'->>'repairResult'='TEMPORARY'",
                        UUID.class,
                        r.id(),
                        r.version() + 1);
        UUID fact = input.newFact() ? completion : input.factId();
        UUID child;
        if (input.newFact()) {
            var type = config(r).orElseThrow(() -> missing("跟踪工单类型"));
            var pins = rules.pin(RULES);
            if (!pins.keySet().containsAll(RULES)) throw missing("跟踪工单规则版本");
            var no = numbers.next(type.numbering, Map.of("wo.type", type.type));
            child =
                    db.queryForObject(
                            """
 insert into maint.work_order(created_at,created_by,updated_at,updated_by,doc_no,status,wo_type_code,priority_code,source_type,applicant_id,applicant_org_id,
 equipment_id,location_id,installation_id,occurred_at,equipment_code,tag_no,owner_org_id,specialty_code,domain_code,pinned,symptom,failure_counted,follow_up_of_wo_id,temporary_fact_id)
 select ?,?,?,?,?,'DRAFT',?,?,'FOLLOW_UP',?,?,equipment_id,location_id,installation_id,occurred_at,equipment_code,tag_no,owner_org_id,specialty_code,domain_code,?::jsonb,?,false,id,?
 from maint.work_order where id=? and version=? returning id
 """,
                            UUID.class,
                            now,
                            user.userId(),
                            now,
                            user.userId(),
                            no,
                            type.type,
                            type.priority,
                            user.userId(),
                            user.orgUnitId(),
                            json.writeValueAsString(pins),
                            input.record().measure(),
                            fact,
                            r.id(),
                            r.version());
            access.requireWrite("WO", child);
        } else {
            child =
                    links(r).stream()
                            .filter(
                                    x ->
                                            !x.parent()
                                                    && fact.equals(x.factId())
                                                    && x.part().equals(input.record().part())
                                                    && x.measure().equals(input.record().measure()))
                            .map(FollowUpLink::orderId)
                            .findFirst()
                            .orElseThrow(() -> missing("本单临时处理原件"));
        }
        db.update(
                "insert into maint.wo_temporary_use(created_at,created_by,updated_at,updated_by,completion_id,fact_id,follow_up_id) values(?,?,?,?,?,?,?)",
                now,
                user.userId(),
                now,
                user.userId(),
                completion,
                fact,
                child);
        return input.newFact() ? Optional.of(new Issued(child, fact)) : Optional.empty();
    }
}
