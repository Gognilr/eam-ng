package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.plant.eam.asset.domain.CriticalityModel;
import com.plant.eam.asset.domain.CriticalityModel.Basis;
import com.plant.eam.asset.domain.CriticalityModel.Scores;
import com.plant.eam.asset.domain.CriticalityModel.Weights;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("AC-ASSET-006 关键性评估纯计算（Q-484、Q-552）")
class AC_ASSET_006_CriticalityModelTest {
    private static final Set<Integer> POINTS = Set.of(1, 3, 5);
    private static final Scores LOW = new Scores(1, 1, 1, 1, 1);
    private static final Weights SAMPLE = weights("0.3", "0.2", "0.3", "0.1", "0.1");
    private static final CriticalityModel MODEL =
            new CriticalityModel(POINTS, SAMPLE, decimal("3.5"), decimal("2.5"), 5, 5);

    @ParameterizedTest
    @CsvSource({
        "0.5475, 3.495, 3.50, B",
        "0.54999999999999999999, 3.49999999999999999998, 3.50, B",
        "0.55, 3.50, 3.50, A",
        "0.0475, 2.495, 2.50, C",
        "0.05, 2.50, 2.50, B",
        "0.0425, 2.485, 2.49, C"
    })
    @DisplayName("AC-ASSET-006 A/B 下限含等号，先用精确分定级，再按 HALF_UP 保留两位")
    void comparesExactScore(String production, String exact, String shown, String level) {
        // 固定 S/E/F 各占 0.1，P 与 M 合计 0.7。该组原始分的总分为 2.4 + 2 × P 权重。
        String maintenance = decimal("0.7").subtract(decimal(production)).toPlainString();
        var model =
                new CriticalityModel(
                        POINTS,
                        weights("0.1", "0.1", production, maintenance, "0.1"),
                        decimal("3.5"),
                        decimal("2.5"),
                        5,
                        5);
        var result = model.evaluate(new Scores(1, 1, 5, 3, 1), null);
        assertThat(result.exactScore()).isEqualByComparingTo(exact);
        assertThat(result.weightedScore()).isEqualTo(decimal(shown));
        assertThat(result.basis()).isEqualTo(Basis.WEIGHTED);
        assertThat(result.level()).isEqualTo(level);
    }

    @ParameterizedTest
    @CsvSource({"5,1,1,1,1,B,2.20", "1,5,1,1,1,C,1.80", "3,3,5,5,5,C,4.00", "1,1,1,1,1,A,1.00"})
    @DisplayName("AC-ASSET-006 本节点强制等级覆盖直接 A 和加权 A，SIS 子类强制 A 仍保留实际得分")
    void honorsLocalClassification(int s, int e, int p, int m, int f, String forced, String score) {
        var scores = new Scores(s, e, p, m, f);
        var result = MODEL.evaluate(scores, forced);
        assertThat(result.level()).isEqualTo(forced);
        assertThat(result.basis()).isEqualTo(Basis.CLASSIFICATION);
        assertThat(result.scores()).isEqualTo(scores);
        assertThat(result.weightedScore()).isEqualTo(decimal(score));
    }

    @ParameterizedTest
    @CsvSource({"5,1,2.20", "1,5,1.80"})
    @DisplayName("AC-ASSET-006 无强制等级，安全或环保命中直接 A，不改实际低分")
    void directA(int s, int e, String shown) {
        var result = MODEL.evaluate(new Scores(s, e, 1, 1, 1), null);
        assertThat(result.level()).isEqualTo("A");
        assertThat(result.basis()).isEqualTo(Basis.DIRECT_A);
        assertThat(result.weightedScore()).isEqualTo(decimal(shown));
    }

    @Test
    @DisplayName("AC-ASSET-006 模型独立控制可选分值、S/E 条件和阈值，后一次评估不改变原结果")
    void usesOnlyTheSuppliedModel() {
        var points = new HashSet<>(Set.of(1, 2, 3, 4, 5));
        var other = new CriticalityModel(points, SAMPLE, decimal("2.20"), decimal("1.8"), 4, 2);
        points.clear();
        var previous = MODEL.evaluate(LOW, "A");
        assertThat(other.evaluate(LOW, null).level()).isEqualTo("C");
        assertThat(other.evaluate(new Scores(4, 1, 1, 1, 1), null).basis())
                .isEqualTo(Basis.DIRECT_A);
        assertThat(other.evaluate(new Scores(1, 2, 1, 1, 1), null).level()).isEqualTo("A");
        assertThat(other.evaluate(new Scores(1, 5, 1, 1, 1), null).level()).isEqualTo("B");
        assertThat(other.evaluate(new Scores(1, 1, 5, 1, 1), null).level()).isEqualTo("A");
        assertThat(MODEL.evaluate(new Scores(1, 1, 5, 1, 1), null).level()).isEqualTo("C");
        assertThat(previous.level()).isEqualTo("A");
        assertThat(MODEL.evaluate(LOW, null).level()).isEqualTo("C");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "D", "a", "SIS"})
    @DisplayName("AC-ASSET-006 分类等级非法不能按名称推断或回退到计算等级")
    void rejectsInvalidLevel(String forced) {
        assertThatIllegalArgumentException().isThrownBy(() -> MODEL.evaluate(LOW, forced));
    }

    @Test
    @DisplayName("AC-ASSET-006 强制和直接条件也不允许丢分、补分或采用模型外分值")
    void rejectsInvalidScores() {
        assertThatIllegalArgumentException().isThrownBy(() -> MODEL.evaluate(null, "A"));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> MODEL.evaluate(new Scores(1, 1, null, 1, 1), "A"));
        for (var scores :
                Set.of(
                        new Scores(2, 1, 1, 1, 1),
                        new Scores(1, 2, 1, 1, 1),
                        new Scores(1, 1, 2, 1, 1),
                        new Scores(1, 1, 1, 2, 1),
                        new Scores(1, 1, 1, 1, 2))) {
            assertThatIllegalArgumentException().isThrownBy(() -> MODEL.evaluate(scores, "B"));
        }
        assertThatIllegalArgumentException()
                .isThrownBy(() -> MODEL.evaluate(new Scores(5, 1, 1, 1, 2), null));
    }

    @Test
    @DisplayName("AC-ASSET-006 模型缺项、权重无效、阈值倒置或直接条件超出可选分值时拒绝")
    void rejectsInvalidModel() {
        var a = decimal("3.5");
        var b = decimal("2.5");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CriticalityModel(null, SAMPLE, a, b, 5, 5));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CriticalityModel(Set.of(), SAMPLE, a, b, 5, 5));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CriticalityModel(POINTS, null, a, b, 5, 5));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CriticalityModel(POINTS, SAMPLE, null, b, 5, 5));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CriticalityModel(POINTS, SAMPLE, b, a, 5, 5));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CriticalityModel(POINTS, SAMPLE, a, b, 2, 5));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CriticalityModel(POINTS, SAMPLE, a, b, 5, 4));
        assertThatIllegalArgumentException().isThrownBy(() -> weights("0", "0", "0", "0", "0"));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> weights("-0.1", "0.2", "0.3", "0.3", "0.3"));
    }

    private static BigDecimal decimal(String value) {
        return new BigDecimal(value);
    }

    private static Weights weights(String s, String e, String p, String m, String f) {
        return new Weights(decimal(s), decimal(e), decimal(p), decimal(m), decimal(f));
    }
}
