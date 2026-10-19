package com.plant.eam.notify.spi;

import java.time.Duration;
import tools.jackson.databind.JsonNode;

/** 钉钉官方工作通知传输口；响应只在内存解析，不进入日志。 */
public interface DingTalkGateway {
    JsonNode send(
            JsonNode secrets, long agentId, String target, String maskedText, Duration timeout);

    JsonNode progress(JsonNode secrets, long agentId, long taskId, Duration timeout);

    JsonNode result(JsonNode secrets, long agentId, long taskId, Duration timeout);
}
