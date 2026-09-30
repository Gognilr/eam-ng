package com.plant.eam.audit.api;

import java.time.LocalDate;
import java.util.UUID;

/** complete=false 表示仍有待封存记录，不能作为完整校验成功凭据。 */
public record AuditRangeResult(
        boolean valid,
        boolean complete,
        long checkedRecords,
        long pendingRecords,
        UUID firstInvalidRecordId,
        LocalDate firstInvalidDigestDay) {}
