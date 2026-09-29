package com.plant.eam.integration.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.SecretEnvelopeApi;
import com.plant.eam.integration.api.IntegrationExecutionContext;
import com.plant.eam.integration.domain.IntegrationErrors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class IntegrationExecutionContextService {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SecretEnvelopeApi secretEnvelopeApi;

    IntegrationExecutionContextService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            SecretEnvelopeApi secretEnvelopeApi) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.secretEnvelopeApi = secretEnvelopeApi;
    }

    IntegrationExecutionContext load(String integrationCode) {
        return jdbcTemplate.query(
                "select code, enabled, mode, params::text as params, secrets_enc from sys.itg_config where code = ?",
                rs -> {
                    if (!rs.next()) {
                        throw new BizException(IntegrationErrors.CONFIGURATION_NOT_FOUND);
                    }
                    return new IntegrationExecutionContext(
                            rs.getString("code"),
                            rs.getBoolean("enabled"),
                            rs.getString("mode"),
                            readJson(rs.getString("params")),
                            decryptJson(rs.getString("secrets_enc")));
                },
                integrationCode);
    }

    private JsonNode decryptJson(String encrypted) {
        if (encrypted == null) {
            return null;
        }
        try {
            return objectMapper.readTree(secretEnvelopeApi.decrypt(encrypted));
        } catch (JacksonException | IllegalArgumentException exception) {
            throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
        }
    }

    private JsonNode readJson(String value) {
        if (value == null) {
            return objectMapper.nullNode();
        }
        try {
            return objectMapper.readTree(value);
        } catch (JacksonException exception) {
            throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
        }
    }
}
