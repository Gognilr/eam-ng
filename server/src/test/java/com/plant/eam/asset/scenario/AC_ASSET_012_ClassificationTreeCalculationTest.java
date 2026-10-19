package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.asset.domain.ClassificationTreeCalculator;
import com.plant.eam.asset.domain.ClassificationTreeCalculator.Node;
import com.plant.eam.common.api.BizException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AC-ASSET-012 分类域与专业继承纯计算；真实域授权仍待集成验收")
class AC_ASSET_012_ClassificationTreeCalculationTest {
    @Test
    void computesUnorderedThreeLevelTreeWithoutMutatingInput() {
        UUID root = UUID.randomUUID();
        UUID group = UUID.randomUUID();
        UUID leaf = UUID.randomUUID();
        var input =
                List.of(
                        new Node(leaf, group, 3, "D-A", null),
                        new Node(root, null, 1, "D-A", "S-A"),
                        new Node(group, root, 2, "D-A", "S-A"));
        var result = ClassificationTreeCalculator.calculate(input);
        assertThat(result.get(leaf).specialtyCode()).isEqualTo("S-A");
        assertThat(result.get(leaf).domainCode()).isEqualTo("D-A");
        assertThat(result.get(leaf).path()).isEqualTo("/" + root + "/" + group + "/" + leaf + "/");
        assertThat(input.getFirst().specialtyCode()).isNull();
        assertThatThrownBy(result::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void allowsSeparateConfiguredDomainsButRejectsCrossDomainParent() {
        UUID root = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        assertThat(
                        ClassificationTreeCalculator.calculate(
                                List.of(
                                        new Node(root, null, 1, "D-A", "S-A"),
                                        new Node(other, null, 1, "D-B", "S-B"))))
                .hasSize(2);
        invalid(
                List.of(
                        new Node(root, null, 1, "D-A", "S-A"),
                        new Node(other, root, 2, "D-B", null)),
                "ASSET-009");
    }

    @Test
    void rejectsSkippedLevelsAndFourthLevel() {
        UUID root = UUID.randomUUID();
        UUID child = UUID.randomUUID();
        invalid(
                List.of(
                        new Node(root, null, 1, "D-A", "S-A"),
                        new Node(child, root, 3, "D-A", null)),
                "ASSET-009");
        invalid(List.of(new Node(root, null, 4, "D-A", "S-A")), "ASSET-009");
        invalid(List.of(new Node(root, null, 2, "D-A", "S-A")), "ASSET-009");
    }

    @Test
    void rejectsMissingRootDomainOrSpecialtyAndConflictingInheritedSpecialty() {
        UUID root = UUID.randomUUID();
        UUID child = UUID.randomUUID();
        invalid(List.of(new Node(root, null, 1, " ", "S-A")), "ASSET-009");
        invalid(List.of(new Node(root, null, 1, "D-A", null)), "ASSET-009");
        invalid(
                List.of(
                        new Node(root, null, 1, "D-A", "S-A"),
                        new Node(child, root, 2, "D-A", "S-B")),
                "ASSET-009");
    }

    @Test
    void rejectsDuplicatesMissingParentsAndCyclesWithoutPartialResult() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        var root = new Node(first, null, 1, "D-A", "S-A");
        invalid(List.of(root, root), "ASSET-008");
        invalid(List.of(root, new Node(second, UUID.randomUUID(), 2, "D-A", null)), "ASSET-008");
        invalid(List.of(root, new Node(second, second, 2, "D-A", null)), "ASSET-008");
        invalid(
                List.of(
                        new Node(first, second, 1, "D-A", "S-A"),
                        new Node(second, first, 2, "D-A", null)),
                "ASSET-008");
    }

    @Test
    void emptySnapshotIsEmptyButNullSnapshotOrIdIsRejected() {
        assertThat(ClassificationTreeCalculator.calculate(List.of())).isEmpty();
        invalid(null, "ASSET-008");
        invalid(List.of(new Node(null, null, 1, "D-A", "S-A")), "ASSET-008");
    }

    private static void invalid(List<Node> input, String code) {
        assertThatThrownBy(() -> ClassificationTreeCalculator.calculate(input))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).code()).isEqualTo(code));
    }
}
