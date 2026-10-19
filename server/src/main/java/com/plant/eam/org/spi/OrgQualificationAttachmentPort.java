package com.plant.eam.org.spi;

import java.util.List;
import java.util.UUID;

/** File-module attachment operations requested by the organization module. */
public interface OrgQualificationAttachmentPort {

    void attach(UUID qualificationId, List<UUID> fileIds);

    boolean hasAttachment(UUID qualificationId);

    /** Validates that the current user uploaded every referenced file and it is still temporary. */
    boolean allTemporaryFilesOwnedByCurrentUser(List<UUID> fileIds);
}
