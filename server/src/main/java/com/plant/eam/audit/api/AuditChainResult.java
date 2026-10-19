package com.plant.eam.audit.api;

import java.util.UUID;

public record AuditChainResult(boolean valid, long checkedRecords, UUID firstInvalidRecordId) {}
