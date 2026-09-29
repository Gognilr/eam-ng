package com.plant.eam.notify.app;

import com.github.jknack.handlebars.Handlebars;
import com.github.jknack.handlebars.HandlebarsException;
import com.plant.eam.common.api.BizException;
import com.plant.eam.notify.domain.NotifyErrors;
import java.io.IOException;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
class NotifyTemplateRenderer {

    private final Handlebars handlebars = new Handlebars();

    String render(String template, Map<String, Object> variables) {
        try {
            return handlebars.compileInline(template).apply(variables);
        } catch (IOException | HandlebarsException exception) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
    }
}
