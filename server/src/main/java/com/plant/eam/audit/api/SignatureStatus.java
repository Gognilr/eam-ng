package com.plant.eam.audit.api;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 签名快照和实时有效性；valid=false 不能作为有效签名呈现。 */
public record SignatureStatus(
        UUID id,
        String signerKind,
        UUID signerUserId,
        UUID signerFieldPersonId,
        String signerName,
        UUID witnessUserId,
        String authMethod,
        String level,
        String inkSource,
        UUID imageFileId,
        UUID inkDataFileId,
        String purpose,
        String statement,
        OffsetDateTime signedAt,
        boolean valid) {}
