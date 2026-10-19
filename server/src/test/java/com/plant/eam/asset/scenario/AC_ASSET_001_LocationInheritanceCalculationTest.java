package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.asset.domain.LocationNodeType;
import com.plant.eam.asset.domain.LocationTreeCalculator;
import com.plant.eam.asset.domain.LocationTreeCalculator.Node;
import com.plant.eam.common.api.BizException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AC-ASSET-001 属地继承与覆盖的纯计算，事务历史及旧单据快照待集成验收")
class AC_ASSET_001_LocationInheritanceCalculationTest {
    @Test
    void inheritsOwnerAndUnitWithoutChangingInputSnapshot() {
        UUID site = UUID.randomUUID();
        UUID unit = UUID.randomUUID();
        UUID area = UUID.randomUUID();
        UUID tag = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        UUID override = UUID.randomUUID();
        var original =
                List.of(
                        new Node(tag, area, LocationNodeType.TAG, null),
                        new Node(site, null, LocationNodeType.SITE, null),
                        new Node(area, unit, LocationNodeType.AREA, override),
                        new Node(unit, site, LocationNodeType.UNIT, owner));
        var result = LocationTreeCalculator.calculate(original);
        assertThat(result.get(tag).effectiveOwnerOrgId()).isEqualTo(override);
        assertThat(result.get(tag).unitId()).isEqualTo(unit);
        assertThat(result.get(unit).effectiveOwnerOrgId()).isEqualTo(owner);
        assertThat(result.get(tag).depth()).isEqualTo(4);
        assertThat(result.get(tag).path())
                .isEqualTo("/" + site + "/" + unit + "/" + area + "/" + tag + "/");
        assertThat(original.getFirst().ownerOrgId()).isNull();
        var changed =
                LocationTreeCalculator.calculate(
                        List.of(
                                new Node(site, null, LocationNodeType.SITE, null),
                                new Node(unit, site, LocationNodeType.UNIT, override),
                                new Node(area, unit, LocationNodeType.AREA, null),
                                new Node(tag, area, LocationNodeType.TAG, null)));
        assertThat(changed.get(area).effectiveOwnerOrgId()).isEqualTo(override);
        assertThat(result.get(unit).effectiveOwnerOrgId()).isEqualTo(owner);
    }

    @Test
    void rejectsBrokenTreeRatherThanReturningPartialResults() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        var node = new Node(first, null, LocationNodeType.SITE, null);
        assertThatThrownBy(() -> LocationTreeCalculator.calculate(List.of(node, node)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(
                        () ->
                                LocationTreeCalculator.calculate(
                                        List.of(
                                                new Node(
                                                        first,
                                                        second,
                                                        LocationNodeType.TAG,
                                                        null))))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(
                        () ->
                                LocationTreeCalculator.calculate(
                                        List.of(
                                                new Node(
                                                        first, second, LocationNodeType.AREA, null),
                                                new Node(
                                                        second,
                                                        first,
                                                        LocationNodeType.AREA,
                                                        null))))
                .isInstanceOf(BizException.class);
    }

    @Test
    void unownedRootStaysUnownedAndTooDeepTreeFails() {
        UUID root = UUID.randomUUID();
        assertThat(
                        LocationTreeCalculator.calculate(
                                        List.of(new Node(root, null, LocationNodeType.SITE, null)))
                                .get(root)
                                .effectiveOwnerOrgId())
                .isNull();
        var nodes = new java.util.ArrayList<Node>();
        UUID parent = null;
        for (int index = 0; index < 28; index++) {
            UUID id = UUID.randomUUID();
            nodes.add(new Node(id, parent, LocationNodeType.AREA, null));
            parent = id;
        }
        assertThatThrownBy(() -> LocationTreeCalculator.calculate(nodes))
                .isInstanceOf(BizException.class);
    }
}
