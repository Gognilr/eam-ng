package com.plant.eam.sync.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@DemoIntegrationTest
@TestPropertySource(properties = "eam.security.trusted-proxies=127.0.0.1")
@DisplayName("AC-SYNC-004 离线操作需服务器可验证证明（Q-210）")
class AC_SYNC_004_OfflineIdentityProofTest extends PostgresTestSupport {

    @Autowired private MockMvc mockMvc;

    @Autowired private JdbcTemplate jdbc;

    @Autowired private Clock clock;

    @Test
    @DisplayName("可信终端上传离线作业许可签发操作但无用户证明时记录 SYNC-001")
    void offlinePermitIssueWithoutUserProofIsRejectedAfterTerminalAuthentication()
            throws Exception {
        UUID deviceId = registerActiveSharedTerminal();
        UUID operationId = UUID.randomUUID();
        UUID entityId = UUID.randomUUID();
        String fingerprint = fingerprint();
        jdbc.update(
                "insert into sys.iam_device_cert (device_id, serial_no, fingerprint, subject, not_before, not_after, status) values (?, ?, ?, ?, ?, ?, 'VALID')",
                deviceId,
                "serial-" + UUID.randomUUID(),
                fingerprint,
                "CN=WP-1.15-terminal-fixture",
                OffsetDateTime.now(clock).minusDays(1),
                OffsetDateTime.now(clock).plusDays(1));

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
                                                        + "\",\"seq\":1,\"opType\":\"permit.issue.submit\","
                                                        + "\"entityId\":\""
                                                        + entityId
                                                        + "\",\"payload\":{},\"fileIds\":[],"
                                                        + "\"deviceTime\":\""
                                                        + OffsetDateTime.now(clock)
                                                        + "\"}]}"))
                        .andReturn();

        assertThat(response.getResponse().getStatus())
                .withFailMessage("响应体：%s", response.getResponse().getContentAsString())
                .isEqualTo(200);
        jsonPath("$.results[0].status").value("REJECTED").match(response);
        jsonPath("$.results[0].code").value("SYNC-001").match(response);

        OperationLog log =
                jdbc.queryForObject(
                        "select op_type, user_id, auth_method, status, code from sys.syn_op_log where op_id = ?",
                        (rs, rowNum) ->
                                new OperationLog(
                                        rs.getString("op_type"),
                                        rs.getObject("user_id", UUID.class),
                                        rs.getString("auth_method"),
                                        rs.getString("status"),
                                        rs.getString("code")),
                        operationId);

        assertThat(log).isNotNull();
        assertThat(log.operationType()).isEqualTo("permit.issue.submit");
        assertThat(log.userId()).isNull();
        assertThat(log.authMethod()).isEqualTo("UNPROVEN");
        assertThat(log.status()).isEqualTo("REJECTED");
        assertThat(log.code()).isEqualTo("SYNC-001");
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
                "WP-1.15 trusted test terminal",
                ownerOrgId);
        return deviceId;
    }

    private static String fingerprint() {
        String half = UUID.randomUUID().toString().replace("-", "");
        return half + half;
    }

    private record OperationLog(
            String operationType, UUID userId, String authMethod, String status, String code) {}
}
