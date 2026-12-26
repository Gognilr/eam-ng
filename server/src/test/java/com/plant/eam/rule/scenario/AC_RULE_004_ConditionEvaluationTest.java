package com.plant.eam.rule.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleRuleFactDef;
import com.plant.eam.common.module.RuleFactType;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.rule.api.FieldWhitelist;
import com.plant.eam.rule.api.SqlField;
import com.plant.eam.rule.app.ConditionTreeEvaluator;
import com.plant.eam.rule.app.ConditionTreeSqlCompiler;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class AC_RULE_004_ConditionEvaluationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ConditionTreeEvaluator evaluator =
            new ConditionTreeEvaluator(
                    Clock.fixed(Instant.parse("2026-09-29T00:00:00Z"), ZoneOffset.UTC), List.of());
    private final ModuleRuleFactDef costFact =
            new ModuleRuleFactDef("wo.cost", "预估费用", RuleFactType.MONEY, null, "工单", null, null);

    private final ConditionTreeSqlCompiler sqlCompiler =
            new ConditionTreeSqlCompiler(
                    evaluator,
                    Clock.fixed(Instant.parse("2026-09-29T00:00:00Z"), ZoneOffset.UTC),
                    List.of());

    @Test
    @DisplayName("AC-RULE-004 空值比较为假且 is_empty 为真")
    void emptyValueUsesDocumentedSemantics() throws Exception {
        var condition =
                objectMapper.readTree(
                        """
                        {"all":[
                          {"fact":"wo.cost","op":"gte","value":10000},
                          {"fact":"wo.cost","op":"is_empty"}
                        ]}
                        """);

        var result =
                evaluator.evaluate(
                        condition,
                        new Facts(java.util.Collections.singletonMap("wo.cost", null)),
                        List.of(costFact));

        assertThat(result.matched()).isFalse();
        assertThat(result.trace()).hasSize(2);
        assertThat(result.trace().get(0).matched()).isFalse();
        assertThat(result.trace().get(1).matched()).isTrue();
        assertThat(result.factsUsed()).containsKey("wo.cost");
    }

    @Test
    @DisplayName("AC-RULE-004 between 两端包含且数字按十进制比较")
    void betweenIncludesBothBounds() throws Exception {
        var condition =
                objectMapper.readTree(
                        "{" + "\"fact\":\"wo.cost\",\"op\":\"between\",\"value\":[100.10,200.20]}");

        var result =
                evaluator.evaluate(
                        condition,
                        new Facts(Map.of("wo.cost", new BigDecimal("100.10"))),
                        List.of(costFact));

        assertThat(result.matched()).isTrue();
    }

    @Test
    @DisplayName("AC-RULE-004 空逻辑组和事实类型不匹配在保存前拒绝")
    void invalidConditionsAreRejected() throws Exception {
        assertThatThrownBy(
                        () ->
                                evaluator.validate(
                                        objectMapper.readTree("{\"all\":[]}"), List.of(costFact)))
                .isInstanceOf(BizException.class)
                .satisfies(
                        exception ->
                                assertThat(((BizException) exception).code())
                                        .isEqualTo("RULE-004"));
        assertThatThrownBy(
                        () ->
                                evaluator.validate(
                                        objectMapper.readTree(
                                                "{\"fact\":\"wo.cost\",\"op\":\"gte\",\"value\":\"高\"}"),
                                        List.of(costFact)))
                .isInstanceOf(BizException.class)
                .satisfies(
                        exception ->
                                assertThat(((BizException) exception).code())
                                        .isEqualTo("RULE-004"));
    }

    @Test
    @DisplayName("AC-RULE-004 SQL 编译只使用白名单列且比较值保持为绑定参数")
    void sqlCompilerUsesWhitelistedColumnsAndBoundValues() throws Exception {
        String supplied = "%' OR 1=1 --";
        var condition =
                objectMapper.readTree(
                        "{\"all\":["
                                + "{\"fact\":\"wo.cost\",\"op\":\"gte\",\"value\":10000.25},"
                                + "{\"fact\":\"wo.code\",\"op\":\"contains\",\"value\":\""
                                + supplied
                                + "\"}]}");
        var fields =
                new FieldWhitelist(
                        Map.of(
                                "wo.cost", new SqlField(RuleFactType.MONEY, "r.estimated_cost"),
                                "wo.code", new SqlField(RuleFactType.STRING, "r.code")));

        var compiled = sqlCompiler.compile(condition, fields);

        assertThat(compiled.sql()).contains("r.estimated_cost >= ?", "strpos(r.code, ?) > 0");
        assertThat(compiled.sql()).doesNotContain(supplied, "wo.cost", "wo.code");
        assertThat(compiled.parameters()).containsExactly(new BigDecimal("10000.25"), supplied);
        assertThatCode(
                        () ->
                                new SqlField(
                                        RuleFactType.STRING,
                                        "r.code); drop table sys.rule_set; --"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("AC-RULE-004 SQL 相对日期编译使用注入时钟并绑定完整区间")
    void relativeDateSqlUsesClockAndInclusiveBounds() throws Exception {
        var condition =
                objectMapper.readTree(
                        "{\"fact\":\"wo.dueDate\",\"op\":\"within_last_days\",\"value\":2}");
        var fields =
                new FieldWhitelist(
                        Map.of("wo.dueDate", new SqlField(RuleFactType.DATE, "r.due_date")));

        var compiled = sqlCompiler.compile(condition, fields);

        assertThat(compiled.sql()).isEqualTo("(r.due_date >= ? and r.due_date <= ?)");
        assertThat(compiled.parameters())
                .containsExactly(
                        java.time.LocalDate.parse("2026-09-27"),
                        java.time.LocalDate.parse("2026-09-29"));
    }

    @Test
    @DisplayName("AC-RULE-004 SQL 关系运算没有注册解析器时拒绝编译")
    void relationSqlFailsClosedWithoutResolver() throws Exception {
        var condition =
                objectMapper.readTree(
                        "{\"fact\":\"wo.ownerOrgId\",\"op\":\"has_tag\",\"value\":\"OPS\"}");
        var fields =
                new FieldWhitelist(
                        Map.of("wo.ownerOrgId", new SqlField(RuleFactType.ORG, "r.owner_org_id")));

        assertThatThrownBy(() -> sqlCompiler.compile(condition, fields))
                .isInstanceOf(com.plant.eam.common.api.BizException.class)
                .satisfies(
                        exception ->
                                assertThat(
                                                ((com.plant.eam.common.api.BizException) exception)
                                                        .code())
                                        .isEqualTo("RULE-005"));
    }

    @Test
    @DisplayName("AC-RULE-004 Q-594 缺失不等于零，否定比较不能单独证明评估事实齐全")
    void explicitEvidenceBeforeEvaluation() throws Exception {
        // Q-635 隔离试算，未确认的事实不传入。样本不注册为业务规则。
        var fields =
                List.of(
                        new ModuleRuleFactDef(
                                "wo.estCostTotal",
                                "费用",
                                RuleFactType.MONEY,
                                null,
                                "工单",
                                null,
                                null),
                        new ModuleRuleFactDef(
                                "wo.repairMode", "方式", RuleFactType.STRING, null, "工单", null, null),
                        new ModuleRuleFactDef(
                                "wo.needShutdown",
                                "停机",
                                RuleFactType.BOOLEAN,
                                null,
                                "工单",
                                null,
                                null));
        var negated =
                objectMapper.readTree(
                        """
            {"not":{"fact":"wo.estCostTotal","op":"gt","value":0}}
            """);
        assertThat(evaluator.evaluate(negated, new Facts(Map.of()), fields).matched()).isTrue();
        var explicit =
                objectMapper.readTree(
                        """
            {"all":[{"fact":"wo.estCostTotal","op":"eq","value":0},
                {"fact":"wo.repairMode","op":"eq","value":"SELF"},
                {"any":[{"fact":"wo.needShutdown","op":"is_true"},{"fact":"wo.needShutdown","op":"is_false"}]}]}
            """);
        Map<String, Object> confirmed =
                Map.of(
                        "wo.estCostTotal",
                        BigDecimal.ZERO,
                        "wo.repairMode",
                        "SELF",
                        "wo.needShutdown",
                        false);
        for (String key : confirmed.keySet()) {
            var facts = new java.util.LinkedHashMap<>(confirmed);
            facts.remove(key);
            assertThat(evaluator.evaluate(explicit, new Facts(facts), fields).matched())
                    .as(key)
                    .isFalse();
            facts.put(key, null);
            assertThat(evaluator.evaluate(explicit, new Facts(facts), fields).matched())
                    .as(key)
                    .isFalse();
        }
        var match = evaluator.evaluate(explicit, new Facts(confirmed), fields);
        assertThat(match.matched()).isTrue();
        assertThat(match.factsUsed()).containsAllEntriesOf(confirmed);
        var stopped = new java.util.LinkedHashMap<>(confirmed);
        stopped.put("wo.needShutdown", true);
        assertThat(evaluator.evaluate(explicit, new Facts(stopped), fields).matched()).isTrue();
        var paid = new java.util.LinkedHashMap<>(confirmed);
        paid.put("wo.estCostTotal", new BigDecimal("0.01"));
        assertThat(evaluator.evaluate(explicit, new Facts(paid), fields).matched()).isFalse();
    }
}
