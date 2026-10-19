package com.plant.eam.iam.api;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Exposes server-resolved mobile identity to modules that implement the mAPI protocol. */
public interface MobileIdentityApi {

    MobileTerminal currentTerminal();

    boolean currentUserWithinTerminalScope();

    List<OfflineCredential> offlineCredentialsForCurrentTerminal();

    void recordSyncForCurrentTerminal(String appVersion, OffsetDateTime syncedAt);

    record MobileTerminal(
            UUID deviceId,
            String deviceNo,
            String deviceKind,
            String mode,
            UUID ownerOrgId,
            UUID ownerUserId,
            String status) {}

    record OfflineCredential(
            UUID userId,
            String name,
            String employeeNo,
            String qrHash,
            String cardHash,
            String cardSalt,
            String pinHash) {}
}
