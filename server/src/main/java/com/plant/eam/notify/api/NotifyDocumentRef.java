package com.plant.eam.notify.api;

import java.util.UUID;

public record NotifyDocumentRef(String docType, UUID docId, String route) {}
