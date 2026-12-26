package com.plant.eam.maint.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.maint.spi.WorkFactSource.Kind;
import com.plant.eam.maint.support.WorkEvidenceFixture;
import com.plant.eam.support.*;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.JsonNode;

@org.springframework.boot.test.context.SpringBootTest(
        webEnvironment =
                org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "server.address=127.0.0.1",
            "server.shutdown=immediate",
            "eam.deployment.dmz-https.enabled=false",
            "eam.security.trusted-proxies=127.0.0.1"
        })
@org.springframework.test.context.ActiveProfiles("test")
@org.springframework.context.annotation.Import({
    NoTestUsersConfiguration.class,
    MockMvcTestConfiguration.class
})
@DisplayName("AC-SYNC-001 回环 HTTP 实际共用终端登录和维修补传，代理指纹与现场结论为夹具")
class AC_SYNC_001_MobileWorkHttpTest extends WorkEvidenceFixture {
    @Autowired org.springframework.core.env.Environment environment;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired SensitiveFieldApi sensitive;
    final UUID terminal = UUID.randomUUID();
    final String fingerprint = UUID.randomUUID().toString().replace("-", "").repeat(2);
    final HttpClient http =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .proxy(HttpClient.Builder.NO_PROXY)
                    .build();
    String token;

    @BeforeEach
    void prepareMobile() throws Exception {
        setupActor();
        configure();
        authzJdbc.update(
                "insert into sys.iam_device (id,device_no,name,device_kind,mode,owner_org_id,status) values(?,?,'隔离终端','EX_PAD','SHARED',?,'ACTIVE')",
                terminal,
                "R07-" + terminal.toString().substring(0, 8),
                unit);
        authzJdbc.update(
                "insert into sys.iam_device_cert (device_id,serial_no,fingerprint,subject,not_before,not_after,status) values(?,?,?,'CN=fiction',?,?,'VALID')",
                terminal,
                "test-" + terminal,
                fingerprint,
                OffsetDateTime.now(clock).minusDays(1),
                OffsetDateTime.now(clock).plusDays(1));
        var card =
                UUID.randomUUID()
                        .toString()
                        .replace("-", "")
                        .substring(0, 8)
                        .toUpperCase(Locale.ROOT);
        String pin = Integer.toString(new java.security.SecureRandom().nextInt(100000, 1000000));
        authzJdbc.update(
                "update sys.iam_user set card_uid_hmac=?,pin_hash=? where id=?",
                sensitive.protect(card).hash(),
                passwordEncoder.encode(pin),
                users.authorUserId());
        var login =
                mobile(
                        "iam/auth/quick-login",
                        Map.of("credentialType", "CARD", "credential", card, "pin", pin),
                        null);
        assertThat(login.path("loginType").asText()).isEqualTo("CARD_PIN");
        token = login.path("accessToken").asText();
        assertThat(token.isBlank()).isFalse();
    }

    JsonNode mobile(String path, Object payload, String bearer) throws Exception {
        var response = exchange(path, payload, bearer);
        assertThat(response.statusCode()).as(path).isEqualTo(200);
        return objectMapper.readTree(response.body());
    }

    HttpResponse<byte[]> exchange(String path, Object payload, String bearer) throws Exception {
        var uri =
                URI.create(
                        "http://127.0.0.1:"
                                + environment.getRequiredProperty("local.server.port")
                                + "/mapi/v1/"
                                + path);
        var request =
                HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(15))
                        .header("X-Client-Cert-Fingerprint", fingerprint)
                        .header("Content-Type", "application/json");
        if (bearer != null) request.header("Authorization", "Bearer " + bearer);
        var response =
                http.send(
                        request.POST(
                                        HttpRequest.BodyPublishers.ofByteArray(
                                                objectMapper.writeValueAsBytes(payload)))
                                .build(),
                        HttpResponse.BodyHandlers.ofByteArray());
        return response;
    }

    Map<String, Object> op(String action, UUID entity, Map<String, Object> data, List<UUID> files) {
        return Map.of(
                "opId",
                UUID.randomUUID(),
                "seq",
                1,
                "opType",
                "maint.wo." + action,
                "entityId",
                entity,
                "payload",
                data,
                "fileIds",
                files,
                "deviceTime",
                OffsetDateTime.now(clock).toString());
    }

    JsonNode sendOperation(Map<String, Object> op, String bearer) throws Exception {
        return mobile("sync/push", Map.of("receiptVersion", 3, "ops", List.of(op)), bearer)
                .path("results")
                .get(0);
    }

    @Test
    @DisplayName("AC-SYNC-004 无个人证明拒绝，持真实令牌报修丢响应后原号重投不重复受理")
    void reportHttp() throws Exception {
        publish(
                "MAINT_STAGE",
                Map.of(
                        "TERRITORY_CONFIRM",
                        false,
                        "EVALUATION",
                        true,
                        "APPROVAL",
                        true,
                        "ACCEPTANCE",
                        true));
        var denied = sendOperation(op("report", old, report(), List.of()), null);
        assertThat(denied.path("status").asText()).isEqualTo("REJECTED");
        assertThat(denied.path("code").asText()).isEqualTo("SYNC-001");
        var first = op("report", old, report(), List.of());
        assertThat(sendOperation(first, token).path("status").asText()).isEqualTo("APPLIED");
        var again = sendOperation(first, token);
        assertThat(again.path("status").asText()).isEqualTo("DUPLICATE");
        assertThat(again.path("originalStatus").asText()).isEqualTo("APPLIED");
        var tampered = new HashMap<>(first);
        tampered.put("fileIds", List.of(UUID.randomUUID()));
        assertThat(sendOperation(tampered, token).path("status").asText()).isEqualTo("REJECTED");
        var body = Map.of("receiptVersion", 3, "ops", List.of(first));
        authzJdbc.update("update sys.iam_device set status='WIPE_PENDING' where id=?", terminal);
        assertThat(exchange("sync/push", body, token).statusCode()).isEqualTo(403);
        authzJdbc.update(
                "update sys.iam_device_cert set status='REVOKED' where device_id=?", terminal);
        assertThat(exchange("sync/push", body, token).statusCode()).isEqualTo(401);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.work_order where equipment_id=?",
                                Long.class,
                                old))
                .isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.sync_receipt where op_id=? and user_id=? and device_id=?",
                                Long.class,
                                first.get("opId"),
                                users.authorUserId(),
                                terminal))
                .isOne();
    }

    @Test
    @DisplayName("AC-MAINT-018 实际推送带照片的完工，只认原件，拒绝异号和已移除引用")
    void completeHttp() throws Exception {
        id = pending();
        supply();
        var provided = externalKinds();
        provided.removeAll(Set.of(Kind.PHOTO, Kind.DOWNTIME));
        when(owner.supports()).thenReturn(provided);
        assertThat(
                        sendOperation(op("take", id, Map.of("version", 4), List.of()), token)
                                .path("status")
                                .asText())
                .isEqualTo("APPLIED");
        ok(id, "start", 5, Map.of());
        assertThat(
                        sendOperation(
                                        op(
                                                "log",
                                                id,
                                                Map.of("version", 6, "reason", "核对原物"),
                                                List.of()),
                                        token)
                                .path("status")
                                .asText())
                .isEqualTo("APPLIED");
        detachedPhoto();
        var data = new HashMap<>(completionBody());
        authzJdbc.update("update sys.file_ref set removed=false where file_id=?", photo);
        send(
                        "/" + id + "/logs",
                        Map.of(
                                "version",
                                7,
                                "photoId",
                                photo,
                                "shutdownStart",
                                "2020-01-01T23:59:00+08:00",
                                "shutdownEnd",
                                "2020-01-02T00:11:00+08:00"))
                .andExpect(status().isOk());
        authzJdbc.update("update sys.file_ref set removed=true where file_id=?", photo);
        data.put("version", 8);
        assertThat(
                        sendOperation(op("complete", id, data, List.of(photo)), token)
                                .path("status")
                                .asText())
                .isEqualTo("REJECTED");
        authzJdbc.update("update sys.file_ref set removed=false where file_id=?", photo);
        for (var files :
                List.of(
                        List.of(UUID.randomUUID()),
                        List.of(photo, UUID.randomUUID()),
                        List.of(photo, photo))) {
            var invalid = op("complete", id, data, files);
            assertThat(sendOperation(invalid, token).path("status").asText()).isEqualTo("REJECTED");
            assertThat(sendOperation(invalid, token).path("originalStatus").asText())
                    .isEqualTo("REJECTED");
        }
        assertThat(getOrder(id).path("version").asInt()).isEqualTo(8);
        var valid = op("complete", id, data, List.of(photo));
        assertThat(sendOperation(valid, token).path("status").asText()).isEqualTo("APPLIED");
        assertThat(sendOperation(valid, token).path("originalStatus").asText())
                .isEqualTo("APPLIED");
        assertThat(getOrder(id).path("status").asText()).isEqualTo("PENDING_ACCEPTANCE");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.sync_receipt where wo_id=? and op_type='maint.wo.complete' and file_ids=array[?]::uuid[]",
                                Long.class,
                                id,
                                photo))
                .isOne();
    }
}
