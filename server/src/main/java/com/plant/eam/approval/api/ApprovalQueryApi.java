package com.plant.eam.approval.api;

import java.util.List;
import java.util.UUID;

public interface ApprovalQueryApi {
    List<ApprovalTaskView> todo(UUID userId);
}
