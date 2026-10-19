package com.plant.eam.notify.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleNotifyEventDef;
import com.plant.eam.common.module.ModuleNotifyVariableDef;
import com.plant.eam.common.module.NotifyVariableSensitivity;
import com.plant.eam.notify.domain.NotifyErrors;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
class NotifyTemplateValidator {
    private static final Pattern VARIABLE =
            Pattern.compile("\\{\\{\\s*([A-Za-z][A-Za-z0-9_]*)\\s*}}");
    private static final Pattern SIMPLE_TEMPLATE =
            Pattern.compile("(?:[^{}]|\\{\\{\\s*[A-Za-z][A-Za-z0-9_]*\\s*}})*");

    void validate(String title, String body, String masked, ModuleNotifyEventDef event) {
        Map<String, ModuleNotifyVariableDef> variables =
                event.variables().stream()
                        .collect(
                                Collectors.toMap(
                                        ModuleNotifyVariableDef::code, variable -> variable));
        if (!templateValid(title, variables.keySet())
                || !templateValid(body, variables.keySet())
                || masked != null && !templateValid(masked, variables.keySet())) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        if (masked != null) {
            Matcher matcher = VARIABLE.matcher(masked);
            while (matcher.find()) {
                ModuleNotifyVariableDef variable = variables.get(matcher.group(1));
                if (variable.sensitivity() != NotifyVariableSensitivity.SAFE) {
                    throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
                }
            }
        }
    }

    Set<String> referencedVariables(String template) {
        return variablesIn(template);
    }

    private boolean templateValid(String template, Set<String> available) {
        return template != null
                && SIMPLE_TEMPLATE.matcher(template).matches()
                && available.containsAll(variablesIn(template));
    }

    private Set<String> variablesIn(String template) {
        Matcher matcher = VARIABLE.matcher(template);
        java.util.LinkedHashSet<String> result = new java.util.LinkedHashSet<>();
        while (matcher.find()) result.add(matcher.group(1));
        return Set.copyOf(result);
    }
}
