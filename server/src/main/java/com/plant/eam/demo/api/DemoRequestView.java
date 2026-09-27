package com.plant.eam.demo.api;

import com.plant.eam.file.api.FileInfo;
import com.plant.eam.lifecycle.api.ActionInfo;
import com.plant.eam.lifecycle.api.StateLogEntry;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record DemoRequestView(
        UUID id,
        String title,
        String description,
        UUID ownerOrgId,
        UUID applicantUserId,
        UUID approverUserId,
        String status,
        long version,
        OffsetDateTime createdAt,
        List<FileInfo> attachments,
        List<StateLogEntry> stateLogs,
        List<ActionInfo> availableActions) {}
