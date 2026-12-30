package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.ExecutionModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.written;
import static com.plant.eam.inspection.domain.ExecutionRules.targets;
import static com.plant.eam.inspection.domain.InspectionWindows.ZONE;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.inspection.app.ExecutionStore.Task;
import com.plant.eam.rule.api.*;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@NoDataScope(reason = "仅针对已锁任务的首次缺失明细评估。按该任务已知作业组、主要执行人和命中规则生成，不开放查询")
class InspectionPenaltyPolicy {
    private static final int POINTS_SCALE = 2;
    private static final int POINTS_INTEGER_DIGITS = 4;

    private static final String TYPE = "INSP_PENALTY";
    private final JdbcTemplate db;
    private final RuleEngine rules;
    private final TransactionTemplate separate;

    InspectionPenaltyPolicy(JdbcTemplate db, RuleEngine rules, PlatformTransactionManager tx) {
        this.db = db;
        this.rules = rules;
        this.separate = new TransactionTemplate(tx);
        separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    void evaluate(Task task, InspectionAssessment result) {
        if (!result.penaltyEnabled()) return;
        // 补交时只读原判，不把同一缺失再次分配给后来接手的人。
        if (!"MISSED".equals(result.kind()) && "MISSED".equals(task.status())) return;
        var period = YearMonth.from(task.start().atZoneSameInstant(ZONE));
        if (result.timeSuspect()
                || !period.equals(YearMonth.from(task.end().atZoneSameInstant(ZONE)))) {
            save(result, null, "REVIEW");
            return;
        }
        var keys = new LinkedHashMap<String, List<String>>();
        if ("MISSED".equals(result.kind())) keys.put("TASK", List.of(task.id().toString()));
        if (!result.missedPoints().isEmpty())
            keys.put("POINT", result.missedPoints().stream().map(Object::toString).toList());
        if (!result.missedItems().isEmpty())
            keys.put(
                    "ITEM",
                    result.missedItems().stream()
                            .map(
                                    m ->
                                            m.seq()
                                                    + "/"
                                                    + m.equipmentId()
                                                    + "/"
                                                    + m.checkItemId()
                                                    + "/"
                                                    + Objects.toString(m.pointCode(), ""))
                            .toList());
        if (keys.isEmpty()) return;
        // 规则引擎对未发布、无匹配均抛出异常。隔离求值，以免没有配置时回滚原巡检。
        UUID version;
        try {
            version = separate.execute(s -> rules.pin(Set.of(TYPE)).get(TYPE));
        } catch (BizException unavailable) {
            if (!"RULE-001".equals(unavailable.code())) throw unavailable;
            save(result, null, "UNCONFIGURED");
            return;
        }
        String outcome = "NO_MATCH";
        for (var entry : keys.entrySet()) {
            var facts = new LinkedHashMap<String, Object>();
            facts.put("task.layer", task.plan().layer().name());
            facts.put("task.execOrgId", task.plan().execOrgId());
            facts.put("missed.kind", entry.getKey());
            Decision decision;
            try {
                decision = separate.execute(s -> rules.evaluate(TYPE, version, new Facts(facts)));
            } catch (BizException unmatched) {
                if (!"RULE-002".equals(unmatched.code())) throw unmatched;
                continue;
            }
            var values = decision.outputs();
            String target = Objects.toString(values.get("target"), "");
            if (!(values.get("points") instanceof Number n)
                    || !Set.of("TEAM", "PERSON", "BOTH").contains(target)) {
                outcome = "INVALID";
                continue;
            }
            var points = new BigDecimal(n.toString()).stripTrailingZeros();
            if (points.signum() < 0
                    || points.scale() > POINTS_SCALE
                    || points.precision() - points.scale() > POINTS_INTEGER_DIGITS) {
                outcome = "INVALID";
                continue;
            }
            var people = targets(true, target, task.plan().execOrgId(), task.executor());
            if (people.size() != ("BOTH".equals(target) ? 2 : 1)) outcome = "MISSING_TARGET";
            else if ("NO_MATCH".equals(outcome)) outcome = "MATCHED";
            for (var person : people.entrySet()) {
                boolean team = "TEAM".equals(person.getKey());
                for (String key : entry.getValue())
                    written(
                            db.update(
                                    """
                            insert into inspection.penalty(created_at,task_id,assessment_id,missed_kind,missed_key,
                             target_kind,team_org_id,person_id,points,period,rule_version_id) values(?,?,?,?,?,?,?,?,?,?,?)
                            """,
                                    result.assessedAt(),
                                    task.id(),
                                    result.id(),
                                    entry.getKey(),
                                    key,
                                    person.getKey(),
                                    team ? person.getValue() : null,
                                    team ? null : person.getValue(),
                                    points,
                                    period.toString(),
                                    version));
            }
        }
        save(result, version, outcome);
    }

    private void save(InspectionAssessment result, UUID version, String outcome) {
        written(
                db.update(
                        """
                insert into inspection.penalty_result(assessment_id,evaluated_at,rule_version_id,outcome) values(?,?,?,?)
                """,
                        result.id(),
                        result.assessedAt(),
                        version,
                        outcome));
    }
}
