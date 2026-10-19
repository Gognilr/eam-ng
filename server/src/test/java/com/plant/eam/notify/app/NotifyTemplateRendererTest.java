package com.plant.eam.notify.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleNotifyEventDef;
import com.plant.eam.common.module.ModuleNotifyVariableDef;
import com.plant.eam.common.module.NotifyCategory;
import com.plant.eam.common.module.NotifyVariableSensitivity;
import com.plant.eam.common.module.RuleFactType;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NotifyTemplateRendererTest {

    private final NotifyTemplateRenderer renderer = new NotifyTemplateRenderer();

    @Test
    void rendersHandlebarsVariablesWithHtmlEscaping() {
        assertThat(renderer.render("设备 {{equipmentName}}", Map.of("equipmentName", "<泵>")))
                .isEqualTo("设备 &lt;泵&gt;");
    }

    @Test
    void rejectsHelpersOutsideTheDocumentedVariableGrammar() {
        NotifyTemplateValidator validator = new NotifyTemplateValidator();
        ModuleNotifyEventDef event =
                new ModuleNotifyEventDef(
                        "test.notify",
                        NotifyCategory.RESULT,
                        List.of(
                                new ModuleNotifyVariableDef(
                                        "name",
                                        RuleFactType.STRING,
                                        NotifyVariableSensitivity.SAFE)),
                        "DEMO_REQ",
                        false,
                        List.of());

        assertThatThrownBy(
                        () ->
                                validator.validate(
                                        "通知 {{name}}", "{{#if name}}已填{{/if}}", null, event))
                .isInstanceOf(BizException.class);
    }
}
