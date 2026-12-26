package com.plant.eam.sync.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

@DemoIntegrationTest
@TestPropertySource(properties = "eam.security.trusted-proxies=127.0.0.1")
@DisplayName("AC-SYNC-001 同步操作重复上传只保留一条最终记录")
class AC_SYNC_001_IdempotentRedeliveryTest extends PostgresTestSupport {

    @Autowired private MockMvc mockMvc;

    @Autowired private JdbcTemplate jdbc;

    @Autowired private Clock clock;

    @Autowired private ObjectMapper objectMapper;

    @Test
    @DisplayName("同一可信终端重传已完成的相同操作返回 DUPLICATE 且不增加记录")
    void redeliveryReturnsDuplicateWithoutWritingAnotherFinalRecord() throws Exception {
        UUID deviceId = registerActiveSharedTerminal();
        UUID operationId = UUID.randomUUID();
        UUID entityId = UUID.randomUUID();
        OffsetDateTime deviceTime = OffsetDateTime.parse("2026-09-30T10:15:00Z");
        String operationCode = "permit.issue.submit";
        String fingerprint = fingerprint();
        String requestHash = requestHash(operationId, entityId, operationCode, deviceTime);
        OffsetDateTime receivedAt = OffsetDateTime.now(clock).minusMinutes(1);
        jdbc.update(
                "insert into sys.iam_device_cert (device_id, serial_no, fingerprint, subject, not_before, not_after, status) values (?, ?, ?, ?, ?, ?, 'VALID')",
                deviceId,
                "serial-" + UUID.randomUUID(),
                fingerprint,
                "CN=WP-1.15-idempotency-fixture",
                OffsetDateTime.now(clock).minusDays(1),
                OffsetDateTime.now(clock).plusDays(1));
        jdbc.update(
                "insert into sys.syn_op_log (op_id, device_id, user_id, request_sha256, op_type, entity_id, device_seq, auth_method, device_time, received_at, status, code, message, time_suspect) values (?, ?, null, ?, ?, ?, 1, 'QR_PIN', ?, ?, 'APPLIED', null, null, false)",
                operationId,
                deviceId,
                requestHash,
                operationCode,
                entityId,
                deviceTime,
                receivedAt);

        OffsetDateTime persistedReceivedAt =
                jdbc.queryForObject(
                        "select received_at from sys.syn_op_log where op_id = ?",
                        OffsetDateTime.class,
                        operationId);

        MvcResult legacy =
                mockMvc.perform(
                                post("/mapi/v1/sync/push")
                                        .with(
                                                request -> {
                                                    request.setRemoteAddr("127.0.0.1");
                                                    return request;
                                                })
                                        .header("X-Client-Cert-Fingerprint", fingerprint)
                                        .contentType("application/json")
                                        .content(
                                                "{\"ops\":[{\"opId\":\""
                                                        + operationId
                                                        + "\",\"seq\":1,\"opType\":\""
                                                        + operationCode
                                                        + "\",\"entityId\":\""
                                                        + entityId
                                                        + "\",\"payload\":{},\"fileIds\":[],\"deviceTime\":\""
                                                        + deviceTime
                                                        + "\"}]}"))
                        .andReturn();

        assertThat(legacy.getResponse().getStatus()).isEqualTo(426);
        for (int unsupported : java.util.List.of(1, 2, 4)) {
            String body =
                    new String(
                                    legacy.getRequest().getContentAsByteArray(),
                                    java.nio.charset.StandardCharsets.UTF_8)
                            .replace(
                                    "{\"ops\":",
                                    "{\"receiptVersion\":" + unsupported + ",\"ops\":");
            assertThat(body).contains("\"receiptVersion\":" + unsupported);
            var rejected =
                    mockMvc.perform(
                                    post("/mapi/v1/sync/push")
                                            .with(
                                                    request -> {
                                                        request.setRemoteAddr("127.0.0.1");
                                                        return request;
                                                    })
                                            .header("X-Client-Cert-Fingerprint", fingerprint)
                                            .contentType("application/json")
                                            .content(body))
                            .andReturn();
            assertThat(rejected.getResponse().getStatus()).isEqualTo(426);
            assertThat(rejected.getResponse().getContentAsString()).contains("SYNC-006");
        }
        MvcResult response =
                mockMvc.perform(
                                post("/mapi/v1/sync/push")
                                        .with(
                                                request -> {
                                                    request.setRemoteAddr("127.0.0.1");
                                                    return request;
                                                })
                                        .header("X-Client-Cert-Fingerprint", fingerprint)
                                        .contentType("application/json")
                                        .content(
                                                "{\"receiptVersion\":3,\"ops\":[{\"opId\":\""
                                                        + operationId
                                                        + "\",\"seq\":1,\"opType\":\""
                                                        + operationCode
                                                        + "\",\"entityId\":\""
                                                        + entityId
                                                        + "\",\"payload\":{},\"fileIds\":[],\"deviceTime\":\""
                                                        + deviceTime
                                                        + "\"}]}"))
                        .andReturn();

        assertThat(response.getResponse().getStatus()).isEqualTo(200);
        jsonPath("$.results[0].status").value("DUPLICATE").match(response);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.syn_op_log where op_id = ?",
                                Integer.class,
                                operationId))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "select status from sys.syn_op_log where op_id = ?",
                                String.class,
                                operationId))
                .isEqualTo("APPLIED");
        assertThat(
                        jdbc.queryForObject(
                                "select received_at from sys.syn_op_log where op_id = ?",
                                OffsetDateTime.class,
                                operationId))
                .isEqualTo(persistedReceivedAt);
    }

    private String requestHash(
            UUID operationId, UUID entityId, String operationCode, OffsetDateTime deviceTime)
            throws Exception {
        var canonical = objectMapper.createObjectNode();
        canonical.put("opId", operationId.toString());
        canonical.put("seq", 1);
        canonical.put("opType", operationCode);
        canonical.put("entityId", entityId.toString());
        canonical.set("payload", objectMapper.createObjectNode());
        ArrayNode fileIds = objectMapper.createArrayNode();
        canonical.set("fileIds", fileIds);
        canonical.put("deviceTime", deviceTime.toString());
        return HexFormat.of()
                .formatHex(
                        MessageDigest.getInstance("SHA-256")
                                .digest(objectMapper.writeValueAsBytes(canonical)));
    }

    private UUID registerActiveSharedTerminal() {
        UUID ownerOrgId = UUID.randomUUID();
        String typeCode = "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String unitCode = "U" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        jdbc.update(
                "insert into sys.org_type (id, code, name) values (?, ?, ?)",
                UUID.randomUUID(),
                typeCode,
                typeCode);
        jdbc.update(
                "insert into sys.org_unit (id, parent_id, path, depth, code, name, type_code, status) values (?, null, ?, 1, ?, ?, ?, 'ACTIVE')",
                ownerOrgId,
                "/" + ownerOrgId + "/",
                unitCode,
                unitCode,
                typeCode);
        UUID deviceId = UUID.randomUUID();
        jdbc.update(
                "insert into sys.iam_device (id, device_no, name, device_kind, mode, owner_org_id, status) values (?, ?, ?, 'EX_PAD', 'SHARED', ?, 'ACTIVE')",
                deviceId,
                "TERM-" + deviceId.toString().substring(0, 8),
                "WP-1.15 idempotency test terminal",
                ownerOrgId);
        return deviceId;
    }

    private static String fingerprint() {
        String half = UUID.randomUUID().toString().replace("-", "");
        return half + half;
    }
}
