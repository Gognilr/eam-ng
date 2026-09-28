package com.plant.eam.config.api;

import java.util.List;

public record EffectiveForm(
        String code, String docType, String channel, List<EffectiveFormField> fields) {
    public EffectiveForm {
        fields = List.copyOf(fields);
    }
}
