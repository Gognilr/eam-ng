package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.app.CriticalityModelQueryService;
import com.plant.eam.asset.domain.CriticalityModel.Basis;
import com.plant.eam.asset.domain.CriticalityModel.Scores;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-006 从当前系统参数精确计算，不写评估")
class AC_ASSET_006_CriticalityModelQueryTest extends PostgresTestSupport {
    private static final String CODE = "asset.criticality.model";
    private static final Scores INPUT = new Scores(1, 1, 5, 3, 1);
    private static final String CUSTOM =
            """
            { "allowedScores":[1,2,3,4,5], "directS":4, "directE":2,
              "weights":{"s":0.1,"e":0.1,"p":0.54999999999999999999,"m":0.15000000000000000001,"f":1e-1},
              "aThreshold":3.5, "bThreshold":2.5 }
            """;

    @Autowired JdbcTemplate jdbc;
    @Autowired CriticalityModelQueryService service;
    @Autowired ParamApi parameters;

    @Test
    @DisplayName("AC-ASSET-006 默认值、定制分值和直接条件立即生效，本节点强制优先且旧快照不变")
    void followsActiveParameter() {
        var original = parameters.requiredValue(CODE);
        var previous = service.evaluate(INPUT, null);
        assertThat(previous.result().exactScore()).isEqualByComparingTo("2.4");
        assertThat(previous.result().level()).isEqualTo("C");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> service.evaluate(new Scores(4, 1, 1, 1, 1), null));
        assertThat(service.evaluate(new Scores(5, 1, 1, 1, 1), null).result().basis())
                .isEqualTo(Basis.DIRECT_A);
        assertThat(service.evaluate(new Scores(1, 5, 1, 1, 1), null).result().basis())
                .isEqualTo(Basis.DIRECT_A);
        jdbc.update("update sys.cfg_param set value = ? where code = ?", CUSTOM, CODE);
        var current = service.evaluate(INPUT, null);
        assertThat(current.modelSnapshot()).isEqualTo(CUSTOM);
        assertThat(current.result().exactScore()).isEqualByComparingTo("3.49999999999999999998");
        assertThat(current.result().weightedScore()).isEqualByComparingTo("3.50");
        assertThat(current.result().level()).isEqualTo("B");
        for (var scores : new Scores[] {new Scores(4, 1, 1, 1, 1), new Scores(1, 2, 1, 1, 1)}) {
            assertThat(service.evaluate(scores, null).result().basis()).isEqualTo(Basis.DIRECT_A);
            var forced = service.evaluate(scores, "C");
            assertThat(forced.result().basis()).isEqualTo(Basis.CLASSIFICATION);
            assertThat(forced.result().level()).isEqualTo("C");
            assertThat(forced.modelSnapshot()).isEqualTo(CUSTOM);
        }
        assertThat(service.evaluate(new Scores(5, 5, 1, 1, 1), null).result().level())
                .isEqualTo("C");
        assertThat(previous.modelSnapshot()).isEqualTo(original);
        assertThat(previous.result().level()).isEqualTo("C");
    }

    @Test
    @DisplayName("AC-ASSET-006 A/B 下限按原精度比较，每次仅读取一次并返回同一原文")
    void readsExactlyOncePerEvaluation() {
        var source = mock(ParamApi.class);
        var query = new CriticalityModelQueryService(source);
        var aboveA = CUSTOM.replace("3.5", "3.00000000000000000001");
        var aboveB = CUSTOM.replace("2.5", "3.00000000000000000001");
        when(source.requiredValue(CODE))
                .thenReturn(aboveA, aboveB)
                .thenThrow(new IllegalStateException());
        var scores = new Scores(3, 3, 3, 3, 3);
        var first = query.evaluate(scores, null);
        assertThat(first.modelSnapshot()).isEqualTo(aboveA);
        assertThat(first.result().level()).isEqualTo("B");
        var second = query.evaluate(scores, null);
        assertThat(second.modelSnapshot()).isEqualTo(aboveB);
        assertThat(second.result().level()).isEqualTo("C");
        assertThatThrownBy(() -> query.evaluate(scores, "A"))
                .isInstanceOf(IllegalStateException.class);
        verify(source, times(3)).requiredValue(CODE);
        verifyNoMoreInteractions(source);
    }

    @Test
    @DisplayName("AC-ASSET-006 参数记录缺失时即使有强制等级也不能补默认模型")
    void rejectsMissingParameter() {
        jdbc.update("update sys.cfg_param set code = ? where code = ?", "test.missing.model", CODE);
        assertThatThrownBy(() -> service.evaluate(INPUT, "A"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("CFG-001"));
    }

    static Stream<String> invalidModels() {
        return Stream.of(
                null,
                "",
                " ",
                "null",
                "[]",
                "{}",
                "{",
                CUSTOM + " {}",
                CUSTOM.replace("3.5", "3.5, \"aThreshold\":3.6"),
                CUSTOM.replace("\"s\":", "\"s\":0.9,\"s\":"),
                CUSTOM.replace("3.5", "3.5,\"other\":1"),
                CUSTOM.replace("\"s\":", "\"other\":0,\"s\":"),
                CUSTOM.replace("\"directS\":4,", ""),
                CUSTOM.replace("\"f\":1e-1", "\"f\":null"),
                CUSTOM.replace("3.5", "\"3.5\""),
                CUSTOM.replace("3.5", "2.5"),
                CUSTOM.replace("1e-1", "1e999999999"),
                CUSTOM.replace("1e-1", "1e-999999999"),
                CUSTOM.replace("1e-1", "-0.1"),
                CUSTOM.replace("1,2,3", "1,1,2,3"),
                CUSTOM.replace("1,2,3", "1,2.0,3"),
                CUSTOM.replace("1,2,3", "1,4294967298,3"),
                CUSTOM.replace("directS\":4", "directS\":6"),
                CUSTOM.replace("directE\":2", "directE\":true"));
    }

    @ParameterizedTest
    @MethodSource("invalidModels")
    @DisplayName("AC-ASSET-006 缺项、重复、歧义、溢出及非法模型拒绝计算")
    void rejectsInvalidConfiguration(String invalid) {
        var source = mock(ParamApi.class);
        when(source.requiredValue(CODE)).thenReturn(invalid);
        var query = new CriticalityModelQueryService(source);
        assertThatIllegalArgumentException().isThrownBy(() -> query.evaluate(INPUT, "B"));
    }
}
