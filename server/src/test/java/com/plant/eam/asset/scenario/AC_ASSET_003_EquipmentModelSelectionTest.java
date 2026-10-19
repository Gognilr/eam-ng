package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.api.ModelView;
import com.plant.eam.asset.domain.EquipmentModelSelection;
import com.plant.eam.common.api.BizException;
import java.util.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("AC-ASSET-003 Q-503型号/制造商/子类交叉身份纯校验，非创建授权验收")
class AC_ASSET_003_EquipmentModelSelectionTest {
    final UUID classification = UUID.randomUUID(),
            manufacturer = UUID.randomUUID(),
            modelId = UUID.randomUUID();

    ModelView model(UUID id, UUID maker, UUID kind) {
        return new ModelView(
                id,
                maker,
                "原型号",
                kind,
                JsonMapper.builder().build().readTree("{\"legacy\":7}"),
                UUID.randomUUID(),
                "保留备注",
                false,
                4,
                null,
                null,
                null,
                null,
                List.of());
    }

    @Test
    @DisplayName("AC-ASSET-003 已批准三项严格匹配，不改变原参数/旧版本")
    void matchingSelectionKeepsOriginalIdsAndParameters() {
        var snapshot = model(modelId, manufacturer, classification);
        var original = snapshot.commonAttrs();
        var result =
                EquipmentModelSelection.requireMatches(
                        classification, manufacturer, modelId, snapshot);
        assertThat(result.classId()).isEqualTo(classification);
        assertThat(result.manufacturerId()).isEqualTo(manufacturer);
        assertThat(result.modelId()).isEqualTo(modelId);
        assertThat(snapshot.commonAttrs()).isEqualTo(original);
        assertThat(snapshot.version()).isEqualTo(4);
        assertThat(snapshot.enabled()).isFalse(); // 纯身份计算不能冒充启用守卫。
    }

    @ParameterizedTest
    @ValueSource(strings = {"CLASS", "MANUFACTURER", "MODEL"})
    @DisplayName("AC-ASSET-003 混搭任一引用拒绝，不能以型号替换设备提交归属")
    void mismatchedSelectionIsRejected(String field) {
        var snapshot =
                model(
                        "MODEL".equals(field) ? UUID.randomUUID() : modelId,
                        "MANUFACTURER".equals(field) ? UUID.randomUUID() : manufacturer,
                        "CLASS".equals(field) ? UUID.randomUUID() : classification);
        assertThatThrownBy(
                        () ->
                                EquipmentModelSelection.requireMatches(
                                        classification, manufacturer, modelId, snapshot))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> {
                            assertThat(e.status().value()).isEqualTo(422);
                            assertThat(e.code()).isEqualTo("ASSET-022");
                        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"CLASS", "MANUFACTURER", "MODEL"})
    @DisplayName("AC-ASSET-003 普通录入三引用必填，DDL可空不能作为缺省")
    void missingInputIsRejected(String field) {
        var snapshot = model(modelId, manufacturer, classification);
        assertThatThrownBy(
                        () ->
                                EquipmentModelSelection.requireMatches(
                                        "CLASS".equals(field) ? null : classification,
                                        "MANUFACTURER".equals(field) ? null : manufacturer,
                                        "MODEL".equals(field) ? null : modelId,
                                        snapshot))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(400));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ABSENT", "ID", "MANUFACTURER", "CLASS"})
    @DisplayName("AC-ASSET-003 缺失或不完整服务器快照失败关闭")
    void missingProviderReceiptIsRejected(String field) {
        var snapshot =
                "ABSENT".equals(field)
                        ? null
                        : model(
                                "ID".equals(field) ? null : modelId,
                                "MANUFACTURER".equals(field) ? null : manufacturer,
                                "CLASS".equals(field) ? null : classification);
        assertThatThrownBy(
                        () ->
                                EquipmentModelSelection.requireMatches(
                                        classification, manufacturer, modelId, snapshot))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(403));
    }
}
