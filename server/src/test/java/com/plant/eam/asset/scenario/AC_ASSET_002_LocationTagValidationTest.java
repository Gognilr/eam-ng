package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.asset.domain.LocationNodeType;
import com.plant.eam.asset.domain.LocationTagPolicy;
import com.plant.eam.common.api.BizException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AC-ASSET-002 位号字符与补编依据校验，数据库唯一及并发待集成验收")
class AC_ASSET_002_LocationTagValidationTest {
    @Test
    void refusesLowercaseWhitespaceAndMissingTagWithoutNormalizing() {
        for (String value :
                new String[] {
                    "p-2101", "P 2101", " P-2101", "P-2101 ", "", "泵-1", "A".repeat(51)
                }) {
            assertThatThrownBy(
                            () ->
                                    LocationTagPolicy.validate(
                                            LocationNodeType.TAG, value, "DESIGN", null))
                    .isInstanceOf(BizException.class);
        }
        assertThatThrownBy(
                        () ->
                                LocationTagPolicy.validate(
                                        LocationNodeType.SUB_TAG, null, "DESIGN", null))
                .isInstanceOf(BizException.class);
        assertThatCode(
                        () ->
                                LocationTagPolicy.validate(
                                        LocationNodeType.TAG, "P-2101A", "DESIGN", null))
                .doesNotThrowAnyException();
        assertThatCode(
                        () ->
                                LocationTagPolicy.validate(
                                        LocationNodeType.SITE, null, "DESIGN", null))
                .doesNotThrowAnyException();
    }

    @Test
    void requiresBasisForSupplementAndRejectsUnknownSource() {
        assertThatThrownBy(
                        () ->
                                LocationTagPolicy.validate(
                                        LocationNodeType.TAG, "P-2101A", "SUPPLEMENT", " "))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(
                        () ->
                                LocationTagPolicy.validate(
                                        LocationNodeType.TAG, "P-2101A", "UNKNOWN", null))
                .isInstanceOf(BizException.class);
        assertThatCode(
                        () ->
                                LocationTagPolicy.validate(
                                        LocationNodeType.TAG,
                                        "P-2101A",
                                        "SUPPLEMENT",
                                        "图纸缺少位号，按补编记录登记"))
                .doesNotThrowAnyException();
    }
}
