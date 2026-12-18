package com.plant.eam.rule.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.common.module.ModuleRuleFactDef;
import com.plant.eam.common.module.RuleFactType;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.rule.api.FieldWhitelist;
import com.plant.eam.rule.api.SqlField;
import com.plant.eam.rule.app.ConditionTreeEvaluator;
import com.plant.eam.rule.app.ConditionTreeSqlCompiler;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class AC_RULE_004_NegatedSqlNullTest {

    @Test
    @DisplayName("AC-RULE-004 日期缺失时，SQL 的非、组合非和双重非与内存规则选中相同记录")
    void negationSelectsTheSameRowsAsEvaluation() throws Exception {
        var mapper = new ObjectMapper();
        var clock = Clock.systemUTC();
        var evaluator = new ConditionTreeEvaluator(clock, List.of());
        var compiler = new ConditionTreeSqlCompiler(evaluator, clock, List.of());
        var fact = new ModuleRuleFactDef("due", "到期日", RuleFactType.DATE, null, "测试", null, null);
        var fields = new FieldWhitelist(Map.of("due", new SqlField(RuleFactType.DATE, "r.due")));
        var dates = Arrays.asList(null, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 2));
        String before =
                """
                {"fact":"due","op":"before","value":"2026-06-02"}""";
        String after =
                """
                {"fact":"due","op":"after","value":"2026-06-02"}""";
        String negated = "{\"not\":" + before + "}";
        try (var db =
                        EmbeddedPostgres.builder()
                                .setServerConfig("unix_socket_directories", "")
                                .setPort(0)
                                .start();
                var conn = db.getPostgresDatabase().getConnection()) {
            for (String json :
                    List.of(
                            negated,
                            "{\"not\":" + negated + "}",
                            "{\"not\":{\"any\":[" + before + "," + after + "]}}")) {
                var condition = mapper.readTree(json);
                var sql = compiler.compile(condition, fields);
                var expected = new ArrayList<Integer>();
                for (int i = 0; i < dates.size(); i++) {
                    var facts = new Facts(Collections.singletonMap("due", dates.get(i)));
                    if (evaluator.evaluate(condition, facts, List.of(fact)).matched()) {
                        expected.add(i);
                    }
                }
                var actual = new ArrayList<Integer>();
                try (var statement =
                        conn.prepareStatement(
                                "select r.id from (values (0, null::date), (1, date '2026-06-01'), (2, date '2026-06-02')) r(id, due) where "
                                        + sql.sql()
                                        + " order by r.id")) {
                    for (int i = 0; i < sql.parameters().size(); i++) {
                        statement.setObject(i + 1, sql.parameters().get(i));
                    }
                    try (var rows = statement.executeQuery()) {
                        while (rows.next()) actual.add(rows.getInt(1));
                    }
                }
                assertThat(actual).as(json).containsExactlyElementsOf(expected);
            }
        }
    }
}
