package com.plant.eam.sync.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.sync.app.SyncContracts.OperationCommand;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@DisplayName("客户端不能声明同步操作身份")
class SyncOperationRequestParserTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("userId、deviceId 和 authMethod 字段逐项拒绝")
    void identityFieldsAreNotAccepted() throws Exception {
        for (String field : List.of("userId", "deviceId", "authMethod")) {
            JsonNode operation = objectMapper.readTree(operationJson(field));

            assertThatThrownBy(() -> SyncOperationRequestParser.parse(operation))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("同步操作包含未声明字段");
        }
    }

    @Test
    @DisplayName("规范操作仅保留终端提交的操作数据，不产生认证主体字段")
    void acceptedOperationContainsNoClientIdentity() throws Exception {
        JsonNode operation = objectMapper.readTree(operationJson(null));

        OperationCommand parsed = SyncOperationRequestParser.parse(operation);

        assertThat(parsed.opId()).hasToString("0192c20a-7b7d-7000-8000-000000000001");
        assertThat(parsed.operationCode()).isEqualTo("insp.record.submit");
        assertThat(OperationCommand.class.getRecordComponents())
                .extracting(java.lang.reflect.RecordComponent::getName)
                .doesNotContain("userId", "deviceId", "authMethod");
    }

    private static String operationJson(String extraField) {
        String extra =
                extraField == null ? "" : ",\"" + extraField + "\":\"untrusted-client-value\"";
        return "{\"opId\":\"0192c20a-7b7d-7000-8000-000000000001\","
                + "\"seq\":1,\"opType\":\"insp.record.submit\","
                + "\"entityId\":\"0192c20a-7b7d-7000-8000-000000000002\","
                + "\"payload\":{},\"fileIds\":[],"
                + "\"deviceTime\":\"2026-09-30T12:00:00Z\""
                + extra
                + "}";
    }
}
