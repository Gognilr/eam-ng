package com.plant.eam.demo.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.common.Ids;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.MockMvcTestConfiguration;
import com.plant.eam.support.NoTestUsersConfiguration;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "server.address=127.0.0.1",
            "server.shutdown=immediate",
            "eam.deployment.dmz-https.enabled=false",
            "eam.security.trusted-proxies=127.0.0.1"
        })
@ActiveProfiles("test")
@Import({NoTestUsersConfiguration.class, MockMvcTestConfiguration.class})
@DisplayName("AC-SYNC-001 示例草稿通过回环 HTTP 同步，终端登记和代理指纹为虚构夹具")
class AC_SYNC_001_DemoRequestSyncTest extends DemoScenarioSupport {
    private static final String DATASET = "demo.approver";
    @Autowired Environment environment;
    @Autowired Ids ids;
    @Autowired SensitiveFieldApi sensitiveFields;
    @Autowired ParamApi parameters;

    private final HttpClient http =
            HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
    private DemoUsers users;
    private UUID device;
    private String fingerprint;
    private String token;
    private long sequence;

    @BeforeEach
    void loginPhone(TestInfo test) throws Exception {
        users = createDemoUsers();
        boolean shared = test.getTags().contains("shared");
        registerPhone(shared);
        if (shared) {
            token = quickLogin(users.authorUserId());
            return;
        }
        var login =
                post(
                        "iam/auth/login",
                        Map.of(
                                "username",
                                users.authorUsername(),
                                "password",
                                users.authorPassword()),
                        null);
        assertThat(login.path("loginType").asString()).isEqualTo("PASSWORD");
        token = login.path("accessToken").asString();
        assertThat(token.isBlank()).isFalse();
    }

    private void registerPhone(boolean shared) {
        device = ids.newId();
        fingerprint = UUID.randomUUID().toString().replace("-", "").repeat(2);
        jdbcTemplate.update(
                "insert into sys.iam_device (id,device_no,name,device_kind,mode,owner_user_id,owner_org_id,status) values(?,?,'示例测试手机','EX_PHONE',?,?,?,'ACTIVE')",
                device,
                "P5-" + device,
                shared ? "SHARED" : "PERSONAL",
                shared ? null : users.authorUserId(),
                shared ? users.authorOrgId() : null);
        var now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.iam_device_cert (device_id,serial_no,fingerprint,subject,not_before,not_after,status) values(?,?,?,'CN=fiction',?,?,'VALID')",
                device,
                "test-" + device,
                fingerprint,
                now.minusDays(1),
                now.plusDays(1));
    }

    private String quickLogin(UUID user) throws Exception {
        String qr = "EAM1:USR:" + UUID.randomUUID().toString().replace("-", "");
        String pin =
                new SecureRandom()
                        .ints(parameters.requiredInteger("iam.pin.length"), 0, 10)
                        .collect(StringBuilder::new, StringBuilder::append, StringBuilder::append)
                        .toString();
        jdbcTemplate.update(
                "update sys.iam_user set qr_token_hmac=?, pin_hash=? where id=?",
                sensitiveFields.protect(qr).hash(),
                passwordEncoder.encode(pin),
                user);
        var login =
                post(
                        "iam/auth/quick-login",
                        Map.of("credentialType", "QR", "credential", qr, "pin", pin),
                        null);
        assertThat(login.path("loginType").asString()).isEqualTo("QR_PIN");
        assertThat(login.path("userId").asString()).isEqualTo(user.toString());
        return login.path("accessToken").asString();
    }

    @Test
    @DisplayName("AC-SYNC-001 AC-DEMO-003/007 手机分片照片与草稿仅入账一次，改摘要拒绝，撤回写范围后隐藏原回执")
    void photoAndReplay() throws Exception {
        UUID file = upload();
        var captured = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        var op = draft(captured, List.of(file));
        assertThat(push(op, token).path("status").asString()).isEqualTo("APPLIED");
        var again = push(op, token);
        assertThat(again.path("status").asString()).isEqualTo("DUPLICATE");
        assertThat(again.path("originalStatus").asString()).isEqualTo("APPLIED");
        var changed = new HashMap<>(op);
        changed.put("fileIds", List.of());
        var conflict = push(changed, token);
        assertThat(conflict.path("status").asString()).isEqualTo("REJECTED");
        assertThat(conflict.path("code").asString()).isEqualTo("SYNC-005");
        assertThat(conflict.hasNonNull("originalStatus")).isFalse();

        var held = selected(pull(List.of()));
        assertThat(
                        jdbcTemplate.update(
                                """
                update sys.auth_scope_rule set access='READ', version=version+1 where role_id in
                (select r.role_id from sys.auth_post_role r join sys.org_person_post p on p.post_id=r.post_id
                join sys.iam_user u on u.person_id=p.person_id where u.id=?)
                """,
                                users.authorUserId()))
                .isOne();
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
        var hidden = push(op, token);
        assertThat(hidden.path("status").asString()).isEqualTo("DUPLICATE");
        assertThat(
                        hidden.hasNonNull("originalStatus")
                                || hidden.hasNonNull("message")
                                || hidden.hasNonNull("code"))
                .isFalse();
        var denied = draft(OffsetDateTime.now(clock), List.of());
        assertThat(push(denied, token).path("code").asString()).isEqualTo("SYNC-004");
        assertNoDraft(denied);
        var cleared = pull(List.of(held));
        assertThat(cleared.path("rows").size()).isZero();
        assertThat(cleared.path("deletes").get(0).asString())
                .isEqualTo(users.approverUserId().toString());

        var id = op.get("entityId");
        assertThat(
                        count(
                                "select count(*) from demo.demo_request where applicant_user_id=?",
                                users.authorUserId()))
                .isOne();
        assertThat(
                        count(
                                """
                select count(*) from demo.demo_request where id=? and owner_org_id=? and applicant_user_id=?
                and approver_user_id=? and status='DRAFT' and approval_instance_id is null and version=0
                and title='手机示例' and description='测试说明' and rule_versions->>'DEMO_APPROVAL_FLOW' is not null
                """,
                                id,
                                users.authorOrgId(),
                                users.authorUserId(),
                                users.approverUserId()))
                .isOne();
        assertThat(
                        count(
                                "select count(*) from sys.lc_state_log where doc_type='DEMO_REQ' and doc_id=? and event='CREATE' and to_state='DRAFT'",
                                id))
                .isOne();
        assertThat(
                        count(
                                "select count(*) from sys.aud_log where action='demo.request.create' and doc_id=?",
                                id))
                .isOne();
        assertThat(
                        count(
                                "select count(*) from sys.file_ref where file_id=? and doc_id=? and doc_type='DEMO_REQ' and category='PHOTO' and not removed",
                                file,
                                id))
                .isOne();
        assertThat(
                        count(
                                "select count(*) from sys.file_object where id=? and status='ACTIVE' and uploader_id=? and device_id=?",
                                file,
                                users.authorUserId(),
                                device))
                .isOne();
        assertThat(count("select count(*) from sys.syn_op_attempt where op_id=?", op.get("opId")))
                .isOne();
        assertThat(
                        count(
                                """
                select count(*) from sys.syn_op_log where op_id=? and entity_id=? and user_id=? and device_id=?
                and device_time=? and received_at>=device_time and auth_method='PASSWORD' and status='APPLIED'
                """,
                                op.get("opId"),
                                id,
                                users.authorUserId(),
                                device,
                                captured))
                .isOne();
    }

    @Test
    @DisplayName("AC-SYNC-001 AC-DEMO-010 审批候选仅显示姓名，版本未变不重传，停用后清退且旧选项不得建单")
    void approverWindow() throws Exception {
        var first = pull(List.of());
        assertThat(first.path("rows").valueStream().map(row -> row.path("id").asString()))
                .doesNotContain(users.authorUserId().toString());
        var held = selected(first);
        var op = draft(OffsetDateTime.now(clock), List.of());
        assertThat(
                        pull(List.of(held))
                                .path("rows")
                                .valueStream()
                                .map(row -> row.path("id").asString()))
                .doesNotContain(users.approverUserId().toString());
        jdbcTemplate.update(
                "update sys.iam_user set status='DISABLED',version=version+1 where id=?",
                users.approverUserId());
        var removed = pull(List.of(held));
        assertThat(removed.path("deletes").get(0).asString())
                .isEqualTo(users.approverUserId().toString());
        assertThat(push(op, token).path("status").asString()).isEqualTo("REJECTED");
        var again = push(op, token);
        assertThat(again.path("status").asString()).isEqualTo("DUPLICATE");
        assertThat(again.path("originalStatus").asString()).isEqualTo("REJECTED");
        assertNoDraft(op);
    }

    @Test
    @DisplayName("AC-SYNC-001 Q-210 只有终端或原时间早于在线窗口均拒绝，载荷不得指定身份")
    void identityAndTime() throws Exception {
        var now = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        var anonymous = draft(now, List.of());
        var historical = draft(now.minusDays(1), List.of());
        for (var op : List.of(anonymous, historical)) {
            var result = push(op, op == anonymous ? null : token);
            assertThat(result.path("status").asString()).isEqualTo("REJECTED");
            assertThat(result.path("code").asString()).isEqualTo("SYNC-001");
            assertThat(
                            count(
                                    "select count(*) from sys.syn_op_attempt where op_id=?",
                                    op.get("opId")))
                    .isZero();
            assertNoDraft(op);
        }
        assertThat(
                        count(
                                "select count(*) from sys.syn_op_log where op_id=? and user_id is null and auth_method='UNPROVEN'",
                                anonymous.get("opId")))
                .isOne();
        assertThat(
                        count(
                                "select count(*) from sys.syn_op_log where op_id=? and user_id=? and device_time=? and status='REJECTED'",
                                historical.get("opId"),
                                users.authorUserId(),
                                now.minusDays(1)))
                .isOne();
        var forged = draft(now, List.of());
        forged.put(
                "payload",
                Map.of(
                        "title",
                        "手机示例",
                        "approverUserId",
                        users.approverUserId(),
                        "ownerOrgId",
                        users.authorOrgId()));
        assertThat(push(forged, token).path("status").asString()).isEqualTo("REJECTED");
        assertNoDraft(forged);
    }

    @Test
    @DisplayName("AC-SYNC-001 AC-DEMO-007 第二张照片不可绑定时整单回滚，原号保持待核")
    void rollbackAttachments() throws Exception {
        UUID first = upload();
        UUID missing = ids.newId();
        var op = draft(OffsetDateTime.now(clock), List.of(first, missing));
        assertThat(push(op, token).path("status").asString()).isEqualTo("PENDING_REVIEW");
        assertThat(push(op, token).path("status").asString()).isEqualTo("PENDING_REVIEW");
        assertNoDraft(op);
        assertThat(
                        count(
                                "select count(*) from sys.file_object where id=? and status='TEMP'",
                                first))
                .isOne();
        assertThat(count("select count(*) from sys.file_ref where file_id=?", first)).isZero();
        assertThat(count("select count(*) from sys.syn_op_attempt where op_id=?", op.get("opId")))
                .isOne();
        assertThat(count("select count(*) from sys.syn_op_log where op_id=?", op.get("opId")))
                .isZero();
    }

    @Test
    @Tag("shared")
    @DisplayName("AC-SYNC-001 AC-DEMO-003/007 Q-669 原人联网确认，四个时点可核，重放和换号仅一份草稿与照片")
    void confirmPhotoAndReplay() throws Exception {
        var confirmed = confirmationTime();
        var filled = confirmed.minusDays(2).withNano(123456789);
        var captured = filled.minusSeconds(15).withOffsetSameInstant(ZoneOffset.UTC);
        UUID file = idAt(captured);
        var op = confirmation(confirmed, filled, captured, file);
        var id = op.get("entityId");
        assertNoDraft(op);
        assertThat(count("select count(*) from sys.file_upload where file_id=?", file)).isZero();
        upload(file);
        assertThat(
                        post("file/uploads/" + file + "/complete", Map.of(), token)
                                .path("id")
                                .asString())
                .isEqualTo(file.toString());
        assertThat(push(op, token).path("status").asString()).isEqualTo("APPLIED");
        var replay = push(op, token);
        assertThat(replay.path("status").asString()).isEqualTo("DUPLICATE");
        assertThat(replay.path("originalStatus").asString()).isEqualTo("APPLIED");
        var changed = new HashMap<>(op);
        changed.put("fileIds", List.of());
        assertThat(push(changed, token).path("code").asString()).isEqualTo("SYNC-005");
        changed = new HashMap<>(op);
        changed.put("opId", idAt(confirmed));
        assertThat(push(changed, token).path("status").asString()).isEqualTo("REJECTED");
        var source = (Map<?, ?>) op.get("payload");
        assertThat(
                        count(
                                """
                select count(*) from demo.demo_request where id=? and local_op_id=?
                and local_snapshot->>'filledAt'=? and local_snapshot->>'capturedAt'=?
                and local_snapshot->>'photoId'=? and local_snapshot->>'confirmationId'=?
                and applicant_user_id=? and owner_org_id=? and approver_user_id=?
                and status='DRAFT' and approval_instance_id is null and version=0
                and title='手机示例' and description='测试说明' and rule_versions->>'DEMO_APPROVAL_FLOW' is not null
                """,
                                id,
                                source.get("localOpId"),
                                filled.toString(),
                                captured.toString(),
                                file.toString(),
                                op.get("opId").toString(),
                                users.authorUserId(),
                                users.authorOrgId(),
                                users.approverUserId()))
                .isOne();
        assertThat(
                        count(
                                """
                select count(*) from sys.syn_op_log where op_id=? and entity_id=? and user_id=? and device_id=?
                and device_time=? and received_at>=device_time and auth_method='QR_PIN' and status='APPLIED'
                and op_type='demo.request.confirm' and not time_suspect
                """,
                                op.get("opId"),
                                id,
                                users.authorUserId(),
                                device,
                                confirmed))
                .isOne();
        assertThat(count("select count(*) from sys.syn_op_attempt where op_id=?", op.get("opId")))
                .isOne();
        assertThat(
                        count(
                                "select count(*) from sys.file_object where id=? and uploader_id=? and device_id=? and status='ACTIVE'",
                                file,
                                users.authorUserId(),
                                device))
                .isOne();
        assertThat(
                        count(
                                "select count(*) from sys.file_ref where file_id=? and doc_id=? and category='PHOTO' and not removed",
                                file,
                                id))
                .isOne();
        assertThat(
                        count(
                                "select count(*) from sys.lc_state_log where doc_id=? and event='CREATE' and to_state='DRAFT'",
                                id))
                .isOne();
        assertThat(
                        count(
                                "select count(*) from sys.aud_log where doc_id=? and action='demo.request.create'",
                                id))
                .isOne();
        assertThat(count("select count(*) from wf.apv_instance where doc_id=?", id)).isZero();
    }

    @Test
    @Tag("shared")
    @DisplayName("AC-SYNC-001 AC-DEMO-003/007 Q-669 无照确认，换班或换机不可认领原单、回执和照片")
    void sharedOwnerAndDevice() throws Exception {
        var now = confirmationTime();
        var filled = now.minusDays(1);
        var op = confirmation(now, filled, null, null);
        assertThat(push(op, token).path("status").asString()).isEqualTo("APPLIED");
        assertThat(
                        count(
                                """
                select count(*) from demo.demo_request where id=? and status='DRAFT' and approval_instance_id is null
                and local_snapshot->>'filledAt'=? and local_snapshot->>'capturedAt' is null and local_snapshot->>'photoId' is null
                """,
                                op.get("entityId"),
                                filled.toString()))
                .isOne();
        assertThat(count("select count(*) from sys.file_ref where doc_id=?", op.get("entityId")))
                .isZero();
        var copied = new HashMap<>(op);
        copied.put("entityId", idAt(filled.minusMinutes(4)));
        copied.put("opId", idAt(now));
        rejected(copied, "COMMON-422");
        var wrongUser = confirmation(now, filled, null, null);
        source(wrongUser).put("owner", users.approverUserId() + "|P5-" + device);
        rejected(wrongUser, "SYNC-004");
        jdbcTemplate.update(
                """
                update sys.org_person set org_unit_id=? where id=(select person_id from sys.iam_user where id=?)
                """,
                users.authorOrgId(),
                users.approverUserId());
        var hidden = push(op, quickLogin(users.approverUserId()));
        assertThat(hidden.path("status").asString()).isEqualTo("DUPLICATE");
        for (String key : List.of("originalStatus", "code", "message"))
            assertThat(hidden.hasNonNull(key)).isFalse();

        var wrongPhone = confirmation(now, filled, null, null);
        var captured = filled.minusSeconds(5);
        var file = upload(idAt(captured));
        registerPhone(true);
        token = quickLogin(users.authorUserId());
        rejected(wrongPhone, "SYNC-004");
        assertThat(push(op, token).path("code").asString()).isEqualTo("SYNC-005");
        rejected(confirmation(now, filled, captured, file), "COMMON-422");
        assertThat(count("select count(*) from sys.file_object where id=? and status='TEMP'", file))
                .isOne();
        assertThat(count("select count(*) from sys.file_ref where file_id=?", file)).isZero();
    }

    @Test
    @Tag("shared")
    @DisplayName("AC-SYNC-001 AC-DEMO-010 Q-210/669 不得改时、冒用旧号、夹带身份、伪造照片或跳过审批人校验")
    void confirmationBoundaries() throws Exception {
        var now = confirmationTime();
        var filled = now.minusDays(1);
        rejected(confirmation(filled, filled.minusDays(1), null, null), "SYNC-001");
        rejected(confirmation(now.plusDays(1), filled, null, null), "COMMON-422");
        rejected(confirmation(now, now.plusMinutes(1), null, null), "COMMON-422");
        rejected(confirmation(now, filled, filled.plusSeconds(1), null), "COMMON-422");
        var wrongTime = confirmation(now, filled, null, null);
        source(wrongTime).put("filledAt", filled.plusSeconds(1).toString());
        rejected(wrongTime, "COMMON-422");
        var oldId = confirmation(now, now, null, null);
        oldId.put("opId", source(oldId).get("localOpId"));
        rejected(oldId, "COMMON-422");
        var forged = confirmation(now, filled, null, null);
        source(forged).put("userId", users.authorUserId());
        rejected(forged, "COMMON-422");
        var nested = confirmation(now, filled, null, null);
        source(nested)
                .put(
                        "draft",
                        Map.of(
                                "title",
                                "示例",
                                "approverUserId",
                                users.approverUserId(),
                                "ownerOrgId",
                                users.authorOrgId()));
        rejected(nested, "COMMON-422");
        var captured = filled.minusSeconds(5);
        UUID file = upload(idAt(captured));
        var tooMany = confirmation(now, filled, captured, file);
        tooMany.put("fileIds", List.of(file, idAt(captured)));
        rejected(tooMany, "COMMON-422");
        var digest = confirmation(now, filled, captured, file);
        source(digest).put("sha256", "0".repeat(64));
        rejected(digest, "COMMON-422");
        assertThat(count("select count(*) from sys.file_object where id=? and status='TEMP'", file))
                .isOne();
        jdbcTemplate.update(
                "update sys.iam_user set status='DISABLED',version=version+1 where id=?",
                users.approverUserId());
        rejected(confirmation(now, filled, null, null), "DEMO-001");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> source(Map<String, Object> op) {
        return (Map<String, Object>) op.get("payload");
    }

    private void rejected(Map<String, Object> op, String code) throws Exception {
        var result = push(op, token);
        assertThat(result.path("status").asString()).isEqualTo("REJECTED");
        assertThat(result.path("code").asString()).isEqualTo(code);
        assertThat(result.hasNonNull("originalStatus")).isFalse();
        assertNoDraft(op);
    }

    private OffsetDateTime confirmationTime() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS).atOffset(ZoneOffset.ofHours(8));
    }

    private UUID idAt(OffsetDateTime time) {
        return new Ids(Clock.fixed(time.toInstant(), clock.getZone())).newId();
    }

    private Map<String, Object> confirmation(
            OffsetDateTime confirmed, OffsetDateTime filled, OffsetDateTime captured, UUID file)
            throws Exception {
        var op = draft(confirmed, file == null ? List.of() : List.of(file));
        var payload = new HashMap<String, Object>();
        payload.put("draft", op.get("payload"));
        payload.put("owner", users.authorUserId() + "|P5-" + device);
        payload.put("localOpId", idAt(filled));
        payload.put("filledAt", filled.toString());
        if (captured != null) {
            payload.put("capturedAt", captured.toString());
            payload.put(
                    "sha256",
                    HexFormat.of()
                            .formatHex(MessageDigest.getInstance("SHA-256").digest(sampleJpeg())));
        }
        op.put("opType", "demo.request.confirm");
        op.put("opId", idAt(confirmed));
        op.put("entityId", idAt(filled.minusMinutes(5)));
        op.put("payload", payload);
        return op;
    }

    private void assertNoDraft(Map<String, Object> op) {
        var id = op.get("entityId");
        assertThat(count("select count(*) from demo.demo_request where id=?", id)).isZero();
        assertThat(count("select count(*) from sys.lc_state_log where doc_id=?", id)).isZero();
        assertThat(count("select count(*) from sys.aud_log where doc_id=?", id)).isZero();
        assertThat(count("select count(*) from sys.file_ref where doc_id=?", id)).isZero();
    }

    private int count(String sql, Object... args) {
        return jdbcTemplate.queryForObject(sql, Integer.class, args);
    }

    private Map<String, Object> draft(OffsetDateTime time, List<UUID> files) {
        return new HashMap<>(
                Map.of(
                        "opId",
                        ids.newId(),
                        "seq",
                        ++sequence,
                        "opType",
                        "demo.request.create",
                        "entityId",
                        ids.newId(),
                        "deviceTime",
                        time.toString(),
                        "fileIds",
                        files,
                        "payload",
                        Map.of(
                                "title",
                                "手机示例",
                                "description",
                                "测试说明",
                                "approverUserId",
                                users.approverUserId())));
    }

    private JsonNode push(Map<String, Object> op, String bearer) throws Exception {
        var results =
                post("sync/push", Map.of("receiptVersion", 3, "ops", List.of(op)), bearer)
                        .path("results");
        assertThat(results.size()).isOne();
        assertThat(results.get(0).path("opId").asString()).isEqualTo(op.get("opId").toString());
        return results.get(0);
    }

    private JsonNode pull(List<Map<String, Object>> local) throws Exception {
        var response =
                post(
                        "sync/pull",
                        Map.of(
                                "appVersion",
                                "1.0.0",
                                "datasets",
                                List.of(DATASET),
                                "windowed",
                                Map.of(DATASET, local)),
                        token);
        var page = response.path("datasets").get(0);
        assertThat(page.path("code").asString()).isEqualTo(DATASET);
        assertThat(page.hasNonNull("cursor")).isFalse();
        assertThat(page.path("hasMore").asBoolean()).isFalse();
        return page;
    }

    private Map<String, Object> selected(JsonNode page) {
        var row =
                page.path("rows")
                        .valueStream()
                        .filter(
                                r ->
                                        users.approverUserId()
                                                .toString()
                                                .equals(r.path("id").asString()))
                        .findFirst()
                        .orElseThrow();
        assertThat(row.path("fields").propertyNames()).containsExactly("displayName");
        assertThat(row.path("fields").path("displayName").asString()).isNotBlank();
        assertThat(row.path("version").asLong()).isNotNegative();
        return Map.of("id", users.approverUserId(), "version", row.path("version").asLong());
    }

    private UUID upload() throws Exception {
        return upload(ids.newId());
    }

    private UUID upload(UUID id) throws Exception {
        byte[] photo = sampleJpeg();
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(photo));
        var session =
                post(
                        "file/uploads",
                        Map.of(
                                "fileId",
                                id,
                                "category",
                                "PHOTO",
                                "originalName",
                                "demo.jpg",
                                "totalSize",
                                photo.length,
                                "expectedSha256",
                                sha),
                        token);
        assertThat(session.path("chunkSize").asInt()).isGreaterThanOrEqualTo(photo.length);
        String path = "file/uploads/" + id;
        var chunk =
                request(path + "/chunks/0", token)
                        .header("Content-Type", "application/octet-stream")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(photo))
                        .build();
        assertThat(http.send(chunk, HttpResponse.BodyHandlers.discarding()).statusCode())
                .isEqualTo(204);
        var info = post(path + "/complete", Map.of(), token);
        assertThat(info.path("id").asString()).isEqualTo(id.toString());
        return id;
    }

    private HttpRequest.Builder request(String path, String bearer) {
        URI uri =
                URI.create(
                        "http://127.0.0.1:"
                                + environment.getRequiredProperty("local.server.port")
                                + "/mapi/v1/"
                                + path);
        var request =
                HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(15))
                        .header("X-Client-Cert-Fingerprint", fingerprint);
        if (bearer != null) request.header("Authorization", "Bearer " + bearer);
        return request;
    }

    private JsonNode post(String path, Object body, String bearer) throws Exception {
        var request =
                request(path, bearer)
                        .header("Content-Type", "application/json")
                        .POST(
                                HttpRequest.BodyPublishers.ofByteArray(
                                        objectMapper.writeValueAsBytes(body)))
                        .build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).as(path).isEqualTo(200);
        return objectMapper.readTree(response.body());
    }
}
