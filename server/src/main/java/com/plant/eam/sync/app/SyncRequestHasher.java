package com.plant.eam.sync.app;

import com.plant.eam.sync.app.SyncContracts.OperationCommand;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Component
final class SyncRequestHasher {

    private final ObjectMapper objectMapper;

    SyncRequestHasher(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    String sha256(OperationCommand command) {
        ObjectNode canonical = objectMapper.createObjectNode();
        canonical.put("opId", command.opId().toString());
        canonical.put("seq", command.sequence());
        canonical.put("opType", command.operationCode());
        if (command.entityId() == null) canonical.putNull("entityId");
        else canonical.put("entityId", command.entityId().toString());
        canonical.set("payload", sorted(command.payload()));
        ArrayNode fileIds = objectMapper.createArrayNode();
        command.fileIds().stream().map(Object::toString).sorted().forEach(fileIds::add);
        canonical.set("fileIds", fileIds);
        canonical.put("deviceTime", command.deviceTime().toString());
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(objectMapper.writeValueAsBytes(canonical)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK 缺少 SHA-256", exception);
        } catch (JacksonException exception) {
            throw new IllegalArgumentException("同步请求无法规范化", exception);
        }
    }

    private JsonNode sorted(JsonNode node) {
        if (node == null) return objectMapper.nullNode();
        if (node.isObject()) {
            ObjectNode result = objectMapper.createObjectNode();
            new TreeMap<>(
                            node.properties().stream()
                                    .collect(
                                            java.util.stream.Collectors.toMap(
                                                    Map.Entry::getKey, Map.Entry::getValue)))
                    .forEach((key, value) -> result.set(key, sorted(value)));
            return result;
        }
        if (node.isArray()) {
            ArrayNode result = objectMapper.createArrayNode();
            node.forEach(item -> result.add(sorted(item)));
            return result;
        }
        return node.deepCopy();
    }
}
