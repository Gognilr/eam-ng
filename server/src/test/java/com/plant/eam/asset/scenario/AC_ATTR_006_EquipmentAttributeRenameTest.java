package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.app.EquipmentAttributeRename;
import org.junit.jupiter.api.*;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayName("AC-ATTR-006 设备参数字段重命名原值与冲突纯计算；非正式迁移或授权验收")
class AC_ATTR_006_EquipmentAttributeRenameTest {
    final ObjectMapper mapper = new ObjectMapper();

    @Test
    void movesCompleteValueWithoutChangingInputOrOtherFields() {
        var input =
                mapper.readTree(
                        "{\"power\":{\"shell\":1.25,\"tube\":2.5},\"other\":[\"原值\",12],\"historic\":null}");
        var snapshot = input.deepCopy();
        var renamed = EquipmentAttributeRename.apply("power", "ratedPower", input);
        assertThat(renamed.has("ratedPower")).isTrue();
        assertThat(renamed.has("power")).isFalse();
        assertThat(renamed.path("ratedPower")).isEqualTo(input.path("power"));
        assertThat(renamed.path("other")).isEqualTo(input.path("other"));
        assertThat(renamed.has("historic")).isTrue();
        ((ObjectNode) renamed.path("ratedPower")).put("shell", 99);
        assertThat(input).isEqualTo(snapshot);
    }

    @Test
    void rejectsOccupiedTargetEvenIfSameValueOrNull() {
        for (String input :
                new String[] {
                    "{\"power\":1,\"ratedPower\":1}", "{\"power\":null,\"ratedPower\":null}"
                })
            assertThatThrownBy(
                            () ->
                                    EquipmentAttributeRename.apply(
                                            "power", "ratedPower", mapper.readTree(input)))
                    .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void missingSourceDoesNotFillDefaultAndNullIsPreserved() {
        assertThat(EquipmentAttributeRename.apply("power", "ratedPower", null)).isNull();
        var input = mapper.readTree("{\"ratedPower\":5,\"other\":1}");
        var result = EquipmentAttributeRename.apply("power", "ratedPower", input);
        assertThat(result).isEqualTo(input);
        assertThat(result).isNotSameAs(input);
        assertThat(
                        EquipmentAttributeRename.apply(
                                "power", "ratedPower", mapper.readTree("{\"power\":null}")))
                .isEqualTo(mapper.readTree("{\"ratedPower\":null}"));
    }

    @Test
    void invalidFieldCodesAndNonObjectsAreRejected() {
        var input = mapper.createObjectNode();
        assertThatThrownBy(() -> EquipmentAttributeRename.apply("power", "power", input))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () -> EquipmentAttributeRename.apply("cells[].power", "ratedPower", input))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> EquipmentAttributeRename.apply("power", "Rated_power", input))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> EquipmentAttributeRename.apply(null, "ratedPower", input))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                EquipmentAttributeRename.apply(
                                        "power", "ratedPower", mapper.createArrayNode()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
