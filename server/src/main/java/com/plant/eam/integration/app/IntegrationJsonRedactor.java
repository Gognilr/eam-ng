package com.plant.eam.integration.app;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Component
class IntegrationJsonRedactor {

    private static final Set<String> SENSITIVE_NAMES =
            Set.of(
                    "authorization",
                    "password",
                    "passwd",
                    "secret",
                    "token",
                    "credential",
                    "credentials",
                    "apikey",
                    "privatekey",
                    "clientsecret",
                    "accesskey");

    private final ObjectMapper objectMapper;

    IntegrationJsonRedactor(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    JsonNode redact(JsonNode value) {
        if (value == null || value.isNull()) {
            return objectMapper.nullNode();
        }
        if (value.isObject()) {
            ObjectNode result = objectMapper.createObjectNode();
            value.properties()
                    .forEach(
                            entry -> {
                                if (sensitive(entry.getKey())) {
                                    result.put(entry.getKey(), "[已脱敏]");
                                } else {
                                    result.set(entry.getKey(), redact(entry.getValue()));
                                }
                            });
            return result;
        }
        if (value.isArray()) {
            ArrayNode result = objectMapper.createArrayNode();
            value.forEach(item -> result.add(redact(item)));
            return result;
        }
        return value.deepCopy();
    }

    boolean hasSecretKey(JsonNode value) {
        if (value == null || value.isNull()) {
            return false;
        }
        if (value.isObject()) {
            for (Map.Entry<String, JsonNode> entry : value.properties()) {
                if (sensitive(entry.getKey()) || hasSecretKey(entry.getValue())) {
                    return true;
                }
            }
            return false;
        }
        if (value.isArray()) {
            return value.valueStream().anyMatch(this::hasSecretKey);
        }
        return false;
    }

    private boolean sensitive(String name) {
        String normalized = name.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
        return SENSITIVE_NAMES.stream().anyMatch(normalized::contains);
    }
}
