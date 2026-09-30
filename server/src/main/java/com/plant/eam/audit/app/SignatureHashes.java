package com.plant.eam.audit.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import tools.jackson.databind.*;

final class SignatureHashes {
    static String hash(ObjectMapper json, JsonNode value) {
        try {
            return bytes(
                    json.writeValueAsString(canonical(value)).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("签名内容不能规范化", e);
        }
    }

    static String bytes(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (Exception e) {
            throw new IllegalStateException("JDK 不支持 SHA-256", e);
        }
    }

    private static Object canonical(JsonNode node) {
        if (node.isObject()) {
            Map<String, Object> result = new TreeMap<>();
            node.properties().forEach(e -> result.put(e.getKey(), canonical(e.getValue())));
            return result;
        }
        if (node.isArray()) {
            List<Object> result = new ArrayList<>();
            node.forEach(v -> result.add(canonical(v)));
            return result;
        }
        return node;
    }
}
