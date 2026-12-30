package com.plant.eam.approval.api;

import java.util.*;
import tools.jackson.databind.JsonNode;

/** B04 仅校验规则给出的本人资格，不替换为空岗兜底或代理人。 */
public interface ApproverMatchApi {
    boolean matches(UUID actor, JsonNode strategies, Map<String, Object> facts);
}
