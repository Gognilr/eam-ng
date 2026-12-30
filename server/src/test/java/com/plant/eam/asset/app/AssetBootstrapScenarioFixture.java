package com.plant.eam.asset.app;

import static org.assertj.core.api.Assertions.*;

import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;

public abstract class AssetBootstrapScenarioFixture {
    protected final void verifyQuantities() {
        assertThat(BomImportDef.quantity(null)).isNull();
        assertThat(BomImportDef.quantity("0.0000")).isEqualByComparingTo(BigDecimal.ZERO);
        for (String value : List.of("-1", "0.00001", "10000000000", "1E2", " 1"))
            assertThatThrownBy(() -> BomImportDef.quantity(value))
                    .isInstanceOf(IllegalArgumentException.class);
    }

    protected final void verifyPipeline() {
        assertThat(PipelineImportDef.pipelineFields(Set.of("attr.medium"))).isFalse();
        assertThat(
                        PipelineImportDef.pipelineFields(
                                Set.of(
                                        "attr.startPoint",
                                        "attr.endPoint",
                                        "attr.medium",
                                        "attr.nominalDiameter",
                                        "attr.pipeGrade",
                                        "attr.designPressure",
                                        "attr.designTemperature",
                                        "attr.operatingPressure",
                                        "attr.operatingTemperature",
                                        "attr.material",
                                        "attr.insulation",
                                        "attr.length",
                                        "attr.corrosionFocus")))
                .isTrue();
    }
}
