package com.plant.eam.notify.api;

import java.util.UUID;

public record NotifyCommand(
        UUID recipientId,
        String eventCode,
        String category,
        String title,
        String body,
        String docType,
        UUID docId) {}
