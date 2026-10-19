package com.plant.eam.notify.api;

/** Create or update a notification template. */
public record NotifyTemplateCommand(
        String code, String titleTemplate, String bodyTemplate, String maskedTemplate) {}
