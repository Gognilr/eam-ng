package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.common.Ids;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.config.api.ParamApi;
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
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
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
@DisplayName("AC-ASSET-010 现场核对通过回环 HTTP 同步，终端登记和代理指纹为虚构夹具")
class AC_ASSET_010_VerificationHttpTest extends EquipmentUpdateFixture {
    private static final String RECORDS = "/api/v1/asset/verify-records";
    private MockHttpSession field;
    private String codeValue;
    private UUID actor;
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

        fixture(true);
        actor =
                ((com.plant.eam.common.security.UserPrincipal)
                                ((SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"))
                                        .getAuthentication()
                                        .getPrincipal())
                        .userId();
        grantUserPermission(actor, "asset:verify:review");
        grantUserPermission(actor, "asset:class:view");
        codeValue =
                jdbcTemplate.queryForObject(
                        "select equip_code from asset.equipment where id=?",
                        String.class,
                        equipment);
        users = createDemoUsers();
        jdbcTemplate.update(
                """
             insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version)
             values(?,?,'READ',ARRAY['EQUIPMENT','ASSET_LOCATION','ASSET_CLASS']::varchar(40)[],'ALL','ALL','ALL',0)
        """,
                UUID.randomUUID(),
                authorRoleId(users));
        for (String p :
                List.of(
                        "asset:equipment:view",
                        "asset:location:view",
                        "asset:class:view",
                        "asset:verify:submit",
                        "asset:verify:review")) grantUserPermission(users.authorUserId(), p);
        field = login(users.authorUsername(), users.authorPassword());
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
                "insert into sys.iam_device (id,device_no,name,device_kind,mode,owner_user_id,owner_org_id,status) values(?,?,'虚构现场终端','EX_PHONE',?,?,?,'ACTIVE')",
                device,
                "V-" + device,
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

    private OffsetDateTime confirmationTime() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS).atOffset(ZoneOffset.ofHours(8));
    }

    private UUID idAt(OffsetDateTime time) {
        return new Ids(Clock.fixed(time.toInstant(), clock.getZone())).newId();
    }

    private JsonNode push(Map<String, Object> op, String bearer) throws Exception {
        var results =
                post("sync/push", Map.of("receiptVersion", 3, "ops", List.of(op)), bearer)
                        .path("results");
        assertThat(results.size()).isOne();
        assertThat(results.get(0).path("opId").asString()).isEqualTo(op.get("opId").toString());
        return results.get(0);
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
                                "fiction.jpg",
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

    private JsonNode mobile(String suffix, int expected) throws Exception {
        var response =
                http.send(
                        request("asset/verify-" + suffix, token).GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).as(suffix).isEqualTo(expected);
        return json.readTree(response.body());
    }

    private JsonNode read(Map<String, Object> op, int expected) throws Exception {
        return mobile("records/" + op.get("entityId"), expected);
    }

    private JsonNode web(String path, MockHttpSession session, int expected) throws Exception {
        var r =
                mockMvc.perform(get(RECORDS + path).session(session))
                        .andExpect(status().is(expected))
                        .andReturn()
                        .getResponse();
        return json.readTree(r.getContentAsByteArray());
    }

    private JsonNode act(String id, String action, Object body, MockHttpSession who, int expected)
            throws Exception {
        var r =
                mockMvc.perform(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                        .post(RECORDS + "/" + id + "/actions/" + action)
                                        .session(who)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(json.writeValueAsBytes(body)))
                        .andExpect(status().is(expected))
                        .andReturn()
                        .getResponse();
        return json.readTree(r.getContentAsByteArray());
    }

    private String owner() {
        return users.authorUserId() + "|V-" + device;
    }

    private Map<String, Object> operation(
            Object entity, String type, Map<String, Object> payload, List<UUID> files) {
        var now = confirmationTime();
        return new HashMap<>(
                Map.of(
                        "opId",
                        idAt(now),
                        "entityId",
                        entity,
                        "opType",
                        "asset.verify." + type,
                        "payload",
                        payload,
                        "fileIds",
                        files,
                        "deviceTime",
                        now.toString(),
                        "seq",
                        ++sequence));
    }

    private Map<String, Object> start(boolean draft, List<UUID> files) throws Exception {
        var data = new HashMap<String, Object>();
        data.put("owner", owner());
        data.put("target", Map.of("equipmentId", equipment, "equipmentVersion", 0));
        data.put("result", "MISMATCH");
        data.put("proposed", Map.of("name", "复核名称"));
        var filled = confirmationTime().minusHours(2);
        if (draft) {
            data.put("localOpId", idAt(filled));
            data.put("filledAt", filled.toString());
        }
        var sha =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sampleJpeg()));
        data.put(
                "photos",
                files.stream()
                        .map(
                                id ->
                                        Map.of(
                                                "fileId",
                                                id.toString(),
                                                "sha256",
                                                sha,
                                                "capturedAt",
                                                java.time.Instant.ofEpochMilli(
                                                                id.getMostSignificantBits() >>> 16)
                                                        .toString()))
                        .toList());
        return operation(ids.newId(), draft ? "confirm" : "submit", data, files);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> payload(Map<String, Object> op) {
        return (Map<String, Object>) op.get("payload");
    }

    private Map<String, Object> submit(Map<String, Object> first, JsonNode receipt) {
        return operation(
                first.get("entityId"),
                "submit",
                new HashMap<>(
                        Map.of(
                                "owner",
                                owner(),
                                "draftId",
                                receipt.path("id").asString(),
                                "confirmationId",
                                first.get("opId"),
                                "version",
                                0)),
                List.of());
    }

    private JsonNode expect(Map<String, Object> op, String expected) throws Exception {
        var result = push(op, token);
        assertThat(result.path("status").asString()).as(result.toString()).isEqualTo(expected);
        return result;
    }

    private int count(String sql, Object... args) {
        return jdbcTemplate.queryForObject(sql, Integer.class, args);
    }

    private int references(UUID f) {
        return count("select count(*) from sys.file_ref where file_id=?", f);
    }

    private int records() {
        return count("select count(*) from asset.verify_record where equipment_id=?", equipment);
    }

    private void revoke(UUID user, String p) {
        jdbcTemplate.update(
                """
 delete from sys.auth_role_permission where permission_code=? and role_id in
 (select r.role_id from sys.iam_user u join sys.org_person_post p on u.person_id=p.person_id
 join sys.auth_post_role r on r.post_id=p.post_id where u.id=?)
 """,
                p,
                user);
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
    }

    @Test
    @DisplayName("AC-ASSET-010 单码重新核对本人权限，草稿表与正式原件分开")
    void target() throws Exception {
        var info = mobile("target?content=EAM1:EQ:" + codeValue, 200);
        assertThat(info.path("target").path("equipmentId").asString())
                .isEqualTo(equipment.toString());
        assertThat(info.path("original").path("name").asString()).isEqualTo("原设备");
        assertThat(info.path("availableActions").toString()).contains("submit", "confirm");
        assertThat(info.toString())
                .doesNotContain(
                        users.authorUserId().toString(), device.toString(), "ownerOrg", "旧参数");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select to_regclass('asset.verify_source') is not null",
                                Boolean.class))
                .isTrue();
        revoke(users.authorUserId(), "asset:equipment:view");
        mobile("target?content=EAM1:EQ:" + codeValue, 404);
        expect(start(false, List.of()), "REJECTED");
        assertThat(records()).isZero();
    }

    @Test
    @Tag("shared")
    @DisplayName("AC-ASSET-010 共用机带照确认只存本人草稿，再次提交才可复核，原图和缩略图逐次核权")
    void draftAndReview() throws Exception {
        var file = upload(idAt(confirmationTime().minusHours(3)));
        var first = start(true, List.of(file));
        expect(first, "APPLIED");
        assertThat(records()).isZero();
        assertThat(references(file)).isOne();
        var draft = read(first, 200);
        var id = draft.path("id").asString();
        assertThat(draft.path("status").asString()).isEqualTo("DRAFT");
        assertThat(draft.path("availableActions").get(0).path("code").asString())
                .isEqualTo("submit");
        assertThat(draft.path("filledAt").asString()).isEqualTo(payload(first).get("filledAt"));
        assertThat(draft.path("confirmationId").asString()).isEqualTo(first.get("opId").toString());
        assertThat(expect(first, "DUPLICATE").path("originalStatus").asString())
                .isEqualTo("APPLIED");
        web("/" + id, session, 404);
        fileAccess(file, session, 404);
        var wrong = submit(first, draft);
        payload(wrong).put("draftId", ids.newId());
        expect(wrong, "REJECTED");
        var altered = submit(first, draft);
        payload(altered).put("proposed", Map.of("name", "替换"));
        expect(altered, "REJECTED");
        assertThat(records()).isZero();
        var second = submit(first, draft);
        expect(second, "APPLIED");
        expect(second, "DUPLICATE");
        expect(submit(first, draft), "REJECTED");
        assertThat(records()).isOne();
        assertThat(references(file)).isOne();
        var current = read(first, 200);
        assertThat(current.path("status").asString()).isEqualTo("PENDING");
        assertThat(current.path("availableActions").size()).isZero();
        assertThat(current.path("receivedAt").isTextual()).isTrue();
        var detail = web("/" + id, session, 200);
        assertThat(detail.path("photos").get(0).path("fileId").asString())
                .isEqualTo(file.toString());
        assertThat(detail.toString())
                .doesNotContain(
                        users.authorUserId().toString(),
                        device.toString(),
                        "sha256",
                        "verifierId",
                        "reviewedBy",
                        "localOpId");
        assertThat(detail.path("original").path("name").asString()).isEqualTo("原设备");
        assertThat(detail.path("proposed").path("name").asString()).isEqualTo("复核名称");
        assertThat(detail.path("availableActions").toString()).contains("apply", "reject");
        fileAccess(file, session, 200);
        act(id, "apply", Map.of("version", 0), field, 403);
        act(id, "apply", Map.of("version", 1), session, 409);
        assertThat(
                        count(
                                "select count(*) from asset.equipment where id=? and name='原设备'",
                                equipment))
                .isOne();
        var done = act(id, "apply", Map.of("version", 0), session, 200);
        assertThat(done.path("status").asString()).isEqualTo("APPLIED");
        assertThat(
                        count(
                                "select count(*) from asset.equipment where id=? and name='复核名称' and version=1",
                                equipment))
                .isOne();
        assertThat(read(first, 200).path("status").asString()).isEqualTo("APPLIED");
        revoke(actor, "asset:equipment:view");
        fileAccess(file, session, 404);
        web("/" + id, session, 404);
    }

    private void fileAccess(UUID file, MockHttpSession session, int expected) throws Exception {
        String path = "/api/v1/file/files/" + file;
        for (String suffix : List.of("/content", "/thumbnail"))
            mockMvc.perform(get(path + suffix).session(session)).andExpect(status().is(expected));
        mockMvc.perform(get(path + "/content").header("Range", "bytes=0-5").session(session))
                .andExpect(status().is(expected == 200 ? 206 : expected));
    }

    @Test
    @DisplayName("AC-ASSET-010 在线本人明确提交，范围内分页计数、原单驳回、重放碰撞")
    void direct() throws Exception {
        var first = start(false, List.of());
        expect(first, "APPLIED");
        expect(first, "DUPLICATE");
        var id = read(first, 200).path("id").asString();
        payload(first).put("proposed", Map.of("name", "串单"));
        expect(first, "REJECTED");
        var second = start(false, List.of());
        expect(second, "APPLIED");
        var hidden = start(false, List.of());
        payload(hidden).put("target", Map.of("equipmentId", oldTarget, "equipmentVersion", 0));
        expect(hidden, "APPLIED");
        web("/" + read(hidden, 200).path("id").asString(), session, 404);
        var a = web("?page=1&size=1&status=PENDING", session, 200);
        var b = web("?page=2&size=1&status=PENDING", session, 200);
        assertThat(a.path("total").asLong()).isEqualTo(2);
        assertThat(a.path("items").size()).isOne();
        assertThat(a.path("items").get(0).path("id").asString())
                .isNotEqualTo(b.path("items").get(0).path("id").asString());
        var end = web("?page=3&size=1&status=PENDING", session, 200);
        assertThat(end.path("total").asLong()).isEqualTo(2);
        assertThat(end.path("items").size()).isZero();
        act(id, "reject", Map.of("version", 0), session, 400);
        var rejected = act(id, "reject", Map.of("version", 0, "comment", "复核不符"), session, 200);
        assertThat(rejected.path("status").asString()).isEqualTo("REJECTED");
        assertThat(web("?status=PENDING", session, 200).path("total").asLong()).isOne();
        assertThat(records()).isEqualTo(2);
    }

    @Test
    @DisplayName("AC-ASSET-010 重要混改关联原申请，未批准、错号与重复办理均不改账")
    void important() throws Exception {
        prepareReview();
        var first = start(false, List.of());
        payload(first)
                .put("proposed", Map.of("name", "核对后", "serialNo", "新出厂号", "useStatus", "SEALED"));
        expect(first, "APPLIED");
        var id = read(first, 200).path("id").asString();
        var referral = act(id, "apply", Map.of("version", 0, "comment", "核实混改"), session, 200);
        assertThat(referral.path("status").asString()).isEqualTo("REFERRED");
        assertThat(referral.path("approvalResult").asString()).isEqualTo("PENDING");
        var review = UUID.fromString(referral.path("reviewId").asString());
        assertThat(web("/" + id, field, 200).toString()).doesNotContain(review.toString());
        var params = Map.of("version", 1, "reviewId", review);
        act(id, "complete", params, session, 409);
        confirmReview(review);
        var approved = web("/" + id, session, 200);
        assertThat(approved.path("approvalResult").asString()).isEqualTo("APPROVED");
        assertThat(approved.path("availableActions").get(0).path("code").asString())
                .isEqualTo("complete");
        act(id, "complete", Map.of("version", 1, "reviewId", UUID.randomUUID()), session, 409);
        assertThat(
                        count(
                                "select count(*) from asset.equipment where id=? and name='原设备' and version=0",
                                equipment))
                .isOne();
        var applied = act(id, "complete", params, session, 200);
        assertThat(applied.path("status").asString()).isEqualTo("APPLIED");
        act(id, "complete", params, session, 409);
        assertThat(
                        count(
                                "select count(*) from asset.equipment where id=? and name='核对后' and serial_no='新出厂号' and version=1 and use_status='RUNNING'",
                                equipment))
                .isOne();
    }

    @Test
    @Tag("shared")
    @DisplayName("AC-ASSET-010 草稿换人换机拒绝，重放隐藏，原安装结束后同位置重装仍不能提交")
    void originalOnly() throws Exception {
        var location = UUID.randomUUID();
        var install = UUID.randomUUID();
        var place = code();
        var org = users.authorOrgId();
        jdbcTemplate.update(
                """
       insert into asset.location(id,path,depth,node_type,code,tag_no,name,owner_org_id,effective_owner_org_id)
       values(?,?,1,'TAG',?,?,'新泵位',?,?)
       """,
                location,
                "/" + location + "/",
                place,
                place,
                org,
                org);
        jdbcTemplate.update(
                "update asset.equipment set location_id=?,tag_no=?,owner_org_id=? where id=?",
                location,
                place,
                org,
                equipment);
        jdbcTemplate.update(
                "insert into asset.install_hist(id,equipment_id,location_id,installed_at) values(?,?,?,?)",
                install,
                equipment,
                location,
                confirmationTime().minusDays(2));
        var locationOnly = mobile("target?content=EAM1:LOC:" + place, 200);
        assertThat(locationOnly.toString())
                .doesNotContain(equipment.toString(), install.toString());
        var target = mobile("target?content=EAM1:EQ:" + codeValue, 200).path("target");
        assertThat(target.path("installationId").asString()).isEqualTo(install.toString());
        var op = start(true, List.of());
        payload(op).put("target", target);
        expect(op, "APPLIED");
        var receipt = read(op, 200);
        var originalFingerprint = fingerprint;
        var originalDevice = device;
        grantUserPermission(users.approverUserId(), "asset:verify:submit");
        // 同班组另一位有权人员可登录共用终端，但不能接管前人的原件。
        jdbcTemplate.update(
                "update sys.org_person set org_unit_id=? where id=(select person_id from sys.iam_user where id=?)",
                users.authorOrgId(),
                users.approverUserId());
        token = quickLogin(users.approverUserId());
        read(op, 404);
        assertThat(expect(op, "DUPLICATE").path("originalStatus").isTextual()).isFalse();
        var foreign = submit(op, receipt);
        payload(foreign).put("owner", users.approverUserId() + "|V-" + device);
        expect(foreign, "REJECTED");
        registerPhone(true);
        token = quickLogin(users.authorUserId());
        read(op, 404);
        expect(op, "REJECTED");
        expect(submit(op, receipt), "REJECTED");
        device = originalDevice;
        fingerprint = originalFingerprint;
        token = quickLogin(users.authorUserId());
        read(op, 200);
        jdbcTemplate.update(
                "update asset.install_hist set removed_at=? where id=?",
                confirmationTime().minusHours(1),
                install);
        jdbcTemplate.update(
                "insert into asset.install_hist(id,equipment_id,location_id,installed_at) values(?,?,?,?)",
                ids.newId(),
                equipment,
                location,
                confirmationTime().minusHours(1));
        read(op, 409);
        expect(submit(op, receipt), "REJECTED");
        assertThat(records()).isZero();
    }

    @Test
    @DisplayName("AC-ASSET-010 文件类型、摘要、同机、原时、回执、借图和错配整笔拒绝")
    void photos() throws Exception {
        var file = upload(idAt(confirmationTime().minusHours(3)));
        var other = upload(idAt(confirmationTime().minusHours(4)));
        var wrong = start(true, List.of(file, other));
        var list = json.valueToTree(payload(wrong).get("photos"));
        ((tools.jackson.databind.node.ObjectNode) list.get(1)).put("sha256", "0".repeat(64));
        payload(wrong).put("photos", list);
        expect(wrong, "REJECTED");
        assertThat(expect(wrong, "DUPLICATE").path("originalStatus").asString())
                .isEqualTo("REJECTED");
        var duplicate = start(true, List.of(file, other));
        duplicate.put("fileIds", List.of(other, file));
        expect(duplicate, "REJECTED");
        var wrongTime = start(true, List.of(file));
        payload(wrongTime).put("filledAt", confirmationTime().minusDays(3).toString());
        expect(wrongTime, "REJECTED");
        var old = start(false, List.of(file));
        var time = confirmationTime().minusDays(1);
        old.put("deviceTime", time.toString());
        old.put("opId", idAt(time));
        assertThat(expect(old, "REJECTED").path("code").asString()).isEqualTo("SYNC-001");
        var originalFingerprint = fingerprint;
        var originalDevice = device;
        registerPhone(false);
        token =
                post(
                                "iam/auth/login",
                                Map.of(
                                        "username",
                                        users.authorUsername(),
                                        "password",
                                        users.authorPassword()),
                                null)
                        .path("accessToken")
                        .asString();
        expect(start(false, List.of(file)), "REJECTED");
        device = originalDevice;
        fingerprint = originalFingerprint;
        token =
                post(
                                "iam/auth/login",
                                Map.of(
                                        "username",
                                        users.authorUsername(),
                                        "password",
                                        users.authorPassword()),
                                null)
                        .path("accessToken")
                        .asString();
        jdbcTemplate.update("update sys.file_object set category='SIGNATURE' where id=?", other);
        expect(start(false, List.of(file, other)), "REJECTED");
        jdbcTemplate.update("update sys.file_object set category='PHOTO' where id=?", other);
        assertThat(references(file)).isZero();
        assertThat(references(other)).isZero();
        assertThat(records()).isZero();
        var good = start(false, List.of(file, other));
        expect(good, "APPLIED");
        var id = read(good, 200).path("id").asString();
        assertThat(references(file)).isOne();
        assertThat(references(other)).isOne();
        expect(start(false, List.of(file)), "REJECTED");
        assertThat(records()).isOne();
        jdbcTemplate.update("update sys.file_ref set removed=true where file_id=?", other);
        fileAccess(file, session, 404);
        web("/" + id, session, 404);
        act(id, "apply", Map.of("version", 0), session, 404);
        assertThat(
                        count(
                                "select count(*) from asset.verify_record where id=? and status='PENDING'",
                                UUID.fromString(id)))
                .isOne();
    }

    @Test
    @DisplayName("AC-ASSET-010 原操作与来源不允许另单再次使用，撤权后不展示原成功回执")
    void revoked() throws Exception {
        var first = start(true, List.of());
        expect(first, "APPLIED");
        var receipt = read(first, 200);
        var replay = operation(ids.newId(), "confirm", payload(first), List.of());
        expect(replay, "REJECTED");
        var wrong = submit(first, receipt);
        payload(wrong).put("confirmationId", ids.newId());
        expect(wrong, "REJECTED");
        var wrongVersion = submit(first, receipt);
        payload(wrongVersion).put("version", 1);
        expect(wrongVersion, "REJECTED");
        revoke(users.authorUserId(), "asset:verify:submit");
        read(first, 403);
        assertThat(expect(first, "DUPLICATE").path("originalStatus").isTextual()).isFalse();
        expect(submit(first, receipt), "REJECTED");
        assertThat(records()).isZero();
        assertThat(
                        count(
                                "select count(*) from asset.verify_source where created_by=? and record_id is null",
                                users.authorUserId()))
                .isOne();
    }
}
