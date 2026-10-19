package com.plant.eam.notify.api;

import java.util.UUID;

public record NotifyTemplateView(
        UUID id, String code, String titleTemplate, String bodyTemplate, String maskedTemplate) {}
