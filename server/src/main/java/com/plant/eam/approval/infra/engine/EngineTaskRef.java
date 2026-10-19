package com.plant.eam.approval.infra.engine;

import java.util.UUID;

public record EngineTaskRef(String id, String nodeCode, String nodeName, UUID assigneeUserId) {}
