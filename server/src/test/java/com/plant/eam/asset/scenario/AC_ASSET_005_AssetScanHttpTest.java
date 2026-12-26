package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.MockMvcTestConfiguration;
import com.plant.eam.support.NoTestUsersConfiguration;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
@DisplayName("AC-ASSET-005 设备码与位置码在线简卡，虚构终端登记和代理指纹")
class AC_ASSET_005_AssetScanHttpTest extends DemoScenarioSupport {
    private static final String WEB = "/api/v1/asset/scan";
    private static final String MOBILE = "/mapi/v1/asset/scan";
    private static final String LOCATION = "?content=EAM1:LOC:L_21.01";
    private static final String EQ = "?content=EAM1:EQ:";
    private static final String CERT = "X-Client-Cert-Fingerprint";
    private static final String PRIVATE = "PRIVATE-FIXTURE";
    private final HttpClient web =
            HttpClient.newBuilder()
                    .proxy(HttpClient.Builder.NO_PROXY)
                    .cookieHandler(new CookieManager())
                    .build();
    private final HttpClient phone =
            HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
    private final String fingerprint = UUID.randomUUID().toString().replace("-", "").repeat(2);
    private final UUID device = UUID.randomUUID();
    @Autowired Environment environment;
    private DemoUsers users;

    @BeforeEach
    void prepare() {
        users = createDemoUsers();
    }

    @Test
    @DisplayName("AC-ASSET-005 未安装、空位、装入、同刻换装和拆下，简卡只随实物带出可信维修时间")
    void currentInstallationAndHistory() throws Exception {
        webLogin();
        var owner = users.authorOrgId();
        jdbcTemplate.update("update sys.org_unit set name='属地一' where id=?", owner);
        var location =
                jdbcTemplate.queryForObject(
                        """
                insert into asset.location(path,depth,node_type,code,tag_no,name,effective_owner_org_id)
                values('/L/',1,'TAG','L_21.01','P-2101','循环泵位',?) returning id
                """,
                        UUID.class,
                        owner);
        var old = equipment("EQ0021001");
        var replacement = equipment("EQ0021002");
        var now = OffsetDateTime.now(clock).withNano(0);
        var repair = now.minusDays(2);
        for (var time : List.of(repair.minusDays(1), repair, now.minusHours(2), now.plusDays(1))) {
            jdbcTemplate.update(
                    """
                insert into asset.equipment_event(equipment_id,event_type,occurred_at,source_doc_type,source_doc_id,
                    source_doc_no,operator_name,title,description,attrs,voided)
                values(?,'REPAIR',?,'WO',uuidv7(),?,?,?,?, '{"note":"PRIVATE-FIXTURE"}',?)
                """,
                    old,
                    time,
                    PRIVATE,
                    PRIVATE,
                    PRIVATE,
                    PRIVATE,
                    time.equals(now.minusHours(2)));
        }
        jdbcTemplate.update(
                """
                insert into asset.equipment_event(equipment_id,event_type,occurred_at,title)
                values(?,'INSPECTION',?,?),(?,'REPAIR',?,?)
                """,
                old,
                now.minusHours(1),
                PRIVATE,
                old,
                now.minusHours(1),
                PRIVATE);
        var vacant = scan(LOCATION);
        assertThat(vacant.path("installation").asString()).isEqualTo("VACANT");
        assertThat(vacant.path("repairStatus").asString()).isEqualTo("NOT_APPLICABLE");
        assertThat(vacant.path("inspectionStatus").asString()).isEqualTo("NOT_APPLICABLE");
        assertThat(vacant.has("equipCode")).isFalse();
        assertThat(scan(EQ + "EQ0021001").path("installation").asString())
                .isEqualTo("NOT_INSTALLED");
        install(old, location, now.minusDays(4));
        var first = scan(EQ + "EQ0021001");
        assertThat(first.propertyNames())
                .containsExactlyInAnyOrder(
                        "asOf",
                        "installation",
                        "equipCode",
                        "equipmentName",
                        "locationCode",
                        "tagNo",
                        "locationName",
                        "ownerOrgName",
                        "specialtyCode",
                        "useStatus",
                        "repairStatus",
                        "lastRepairAt",
                        "inspectionStatus");
        assertThat(first.path("tagNo").asString()).isEqualTo("P-2101");
        assertThat(first.path("locationCode").asString()).isEqualTo("L_21.01");
        assertThat(first.path("installation").asString()).isEqualTo("INSTALLED");
        assertThat(first.path("equipmentName").asString()).isEqualTo("循环泵");
        assertThat(first.path("locationName").asString()).isEqualTo("循环泵位");
        assertThat(first.path("ownerOrgName").asString()).isEqualTo("属地一");
        assertThat(first.path("specialtyCode").asString()).isEqualTo("S-A");
        assertThat(first.path("useStatus").asString()).isEqualTo("STANDBY");
        assertThat(first.path("repairStatus").asString()).isEqualTo("RECORDED");
        assertThat(OffsetDateTime.parse(first.path("lastRepairAt").asString())).isEqualTo(repair);
        assertThat(first.path("inspectionStatus").asString()).isEqualTo("SOURCE_UNAVAILABLE");
        assertThat(withoutTime(first)).isEqualTo(withoutTime(scan(LOCATION)));
        var token = personalLogin();
        assertThat(withoutTime(get(phone, mobile(LOCATION, token), 200)))
                .isEqualTo(withoutTime(first));

        var change = now.minusHours(1);
        remove(old, change);
        install(replacement, location, change);
        var second = scan(LOCATION);
        assertThat(second.path("equipCode").asString()).isEqualTo("EQ0021002");
        assertThat(second.path("repairStatus").asString()).isEqualTo("NO_RECORD");
        assertThat(second.has("lastRepairAt")).isFalse();
        assertThat(withoutTime(second)).isEqualTo(withoutTime(scan(EQ + "EQ0021002")));
        assertThat(withoutTime(get(phone, mobile(LOCATION, token), 200)))
                .isEqualTo(withoutTime(second));
        var detached = scan(EQ + "EQ0021001");
        assertThat(detached.path("installation").asString()).isEqualTo("REMOVED");
        assertThat(detached.propertyNames())
                .doesNotContain("tagNo", "locationCode", "locationName");
        assertThat(detached.path("equipCode").asString()).isEqualTo("EQ0021001");
        assertThat(detached.path("repairStatus").asString()).isEqualTo("RECORDED");
        remove(replacement, now);
        assertThat(withoutTime(scan(LOCATION))).isEqualTo(withoutTime(vacant));
        // 只改夹具履历，造出台账与当前区间矛盾，双向都必须拒绝。
        jdbcTemplate.update(
                "update asset.install_hist set removed_at=null where location_id=?", location);
        get(web, request(WEB + LOCATION), 409);
        get(web, request(WEB + EQ + "EQ0021001"), 409);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from asset.install_hist where location_id=?",
                                Integer.class,
                                location))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("AC-ASSET-005 单码严格匹配，不回显其他用途二维码，不按位号或模糊词检索")
    void strictSingleCode() throws Exception {
        webLogin();
        equipment("EQ0021003");
        var ok = EQ + "EQ0021003";
        for (var query :
                List.of(
                        "",
                        "?content=",
                        "?content=EAM1:USR:" + PRIVATE,
                        "?content=https%3A%2F%2F" + PRIVATE,
                        "?content=EAM1:EQ:EQ002100",
                        "?content=eam1:EQ:EQ0021003",
                        ok + "0",
                        ok + "%20",
                        ok + "%0A",
                        ok + "&content=EAM1:USR:" + PRIVATE,
                        ok + "&q=other",
                        ok + "&content=" + ok.substring(9),
                        "?content=EAM1:LOC:",
                        LOCATION + ":extra",
                        LOCATION + "%25",
                        LOCATION + "123456789012345",
                        "?content=EAM1:LOC:_%27OR%201=1")) {
            get(web, request(WEB + query), 400);
        }
        get(web, request(WEB + EQ + "EQ9999999"), 404);
        jdbcTemplate.update(
                "insert into asset.location(path,depth,node_type,code,tag_no,name) values('/X/',1,'TAG','LOC-X','P-998','位置')");
        get(web, request(WEB + "?content=EAM1:LOC:P-998"), 404);
        get(web, request(WEB + "?content=EAM1:LOC:loc-x"), 404);
        get(web, request(WEB + "?content=EAM1:LOC:LOC-X"), 200);
    }

    @Test
    @DisplayName("AC-ASSET-005 普通手机本人和 Web 同卡，拒绝纯终端、错绑、失效凭据和越权档案")
    void personalPhoneAndAccess() throws Exception {
        var id = equipment("EQ0021004");
        var query = EQ + "EQ0021004";
        var detail = "/api/v1/asset/equipments/" + id;
        get(web, request(WEB + query), 401);
        webLogin();
        get(web, request(detail), 403);
        get(web, request("/api/v1/asset/equipments"), 403);
        var token = personalLogin();
        get(web, request(MOBILE + query), 401);
        get(web, request(MOBILE + query).header(CERT, fingerprint), 401);
        get(phone, mobile(query, token).setHeader(CERT, "f".repeat(64)), 401);
        get(phone, mobile(query, UUID.randomUUID().toString()), 401);
        var card = get(phone, mobile("?content=EAM1%3AEQ%3AEQ0021004", token), 200);
        assertThat(withoutTime(card)).isEqualTo(withoutTime(scan(query)));
        get(phone, mobile("?content=EAM1:PASS:" + PRIVATE, token), 400);
        get(phone, mobile(query + "&content=x", token), 400);
        jdbcTemplate.update(
                "update sys.iam_device set owner_user_id=? where id=?",
                users.approverUserId(),
                device);
        get(phone, mobile(query, token), 403);
        jdbcTemplate.update(
                "update sys.iam_device set owner_user_id=? where id=?",
                users.authorUserId(),
                device);
        jdbcTemplate.update(
                "update sys.iam_app_token set revoked_at=? where device_id=?",
                OffsetDateTime.now(clock),
                device);
        get(phone, mobile(query, token), 401);
        grantUserPermission(users.authorUserId(), "asset:equipment:view");
        get(web, request(detail), 404);
        assertThat(scan(query).path("equipCode").asString()).isEqualTo("EQ0021004");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                id))
                .isZero();
    }

    private UUID equipment(String code) {
        var type =
                jdbcTemplate.queryForObject(
                        """
                insert into asset.equip_class(path,level,code,name,domain_code,specialty_code)
                values('/C/',1,?,'泵','D-A','S-A') returning id
                """,
                        UUID.class,
                        code);
        return jdbcTemplate.queryForObject(
                """
                insert into asset.equipment(equip_code,name,class_id,specialty_code,domain_code,owner_org_id,use_status,serial_no,remark)
                values(?,'循环泵',?,'S-A','D-A',?,'STANDBY',?,?) returning id
                """,
                UUID.class,
                code,
                type,
                users.authorOrgId(),
                PRIVATE,
                PRIVATE);
    }

    private void install(UUID equipment, UUID location, OffsetDateTime time) {
        jdbcTemplate.update(
                "update asset.equipment set location_id=?,tag_no='P-2101' where id=?",
                location,
                equipment);
        jdbcTemplate.update(
                "insert into asset.install_hist(equipment_id,location_id,installed_at) values(?,?,?)",
                equipment,
                location,
                time);
    }

    private void remove(UUID equipment, OffsetDateTime time) {
        jdbcTemplate.update(
                "update asset.install_hist set removed_at=? where equipment_id=? and removed_at is null",
                time,
                equipment);
        // 刻意保留冗余旧位号，扫码不得读出。
        jdbcTemplate.update("update asset.equipment set location_id=null where id=?", equipment);
    }

    private void webLogin() throws Exception {
        var csrf = get(web, request("/api/v1/iam/auth/csrf"), 200);
        login(
                web,
                request("/api/v1/iam/auth/login")
                        .header("X-XSRF-TOKEN", csrf.path("token").asString()));
    }

    private String personalLogin() throws Exception {
        var now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                """
                insert into sys.iam_device(id,device_no,name,device_kind,mode,owner_user_id,status)
                values(?,?,'测试手机','PHONE','PERSONAL',?,'ACTIVE')
                """,
                device,
                "T-" + device,
                users.authorUserId());
        jdbcTemplate.update(
                """
                insert into sys.iam_device_cert(device_id,serial_no,fingerprint,subject,not_before,not_after,status)
                values(?,?,?,'CN=fiction',?,?,'VALID')
                """,
                device,
                "test-" + device,
                fingerprint,
                now.minusDays(1),
                now.plusDays(1));
        var result = login(phone, request("/mapi/v1/iam/auth/login").header(CERT, fingerprint));
        assertThat(result.path("loginType").asString()).isEqualTo("PASSWORD");
        return result.path("accessToken").asString();
    }

    private JsonNode login(HttpClient client, HttpRequest.Builder request) throws Exception {
        var body =
                objectMapper.writeValueAsBytes(
                        Map.of(
                                "username",
                                users.authorUsername(),
                                "password",
                                users.authorPassword()));
        var result =
                client.send(
                        request.header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                                .build(),
                        HttpResponse.BodyHandlers.ofByteArray());
        assertThat(result.statusCode()).isEqualTo(200);
        return objectMapper.readTree(result.body());
    }

    private HttpRequest.Builder mobile(String query, String token) {
        return request(MOBILE + query)
                .header(CERT, fingerprint)
                .header("Authorization", "Bearer " + token);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(
                        URI.create(
                                "http://127.0.0.1:"
                                        + environment.getRequiredProperty("local.server.port")
                                        + path))
                .timeout(Duration.ofSeconds(15));
    }

    private JsonNode scan(String query) throws Exception {
        return get(web, request(WEB + query), 200);
    }

    private JsonNode withoutTime(JsonNode card) {
        var asOf = OffsetDateTime.parse(card.path("asOf").asString());
        assertThat(asOf)
                .isBeforeOrEqualTo(OffsetDateTime.now(clock))
                .isAfter(OffsetDateTime.now(clock).minusMinutes(1));
        var copy = ((tools.jackson.databind.node.ObjectNode) card).deepCopy();
        copy.remove("asOf");
        return copy;
    }

    private JsonNode get(HttpClient client, HttpRequest.Builder request, int expected)
            throws Exception {
        var result = client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(result.statusCode()).isEqualTo(expected);
        assertThat(result.body().contains(PRIVATE)).isFalse();
        if (expected != 200) assertThat(result.body().contains("EAM1")).isFalse();
        return objectMapper.readTree(result.body());
    }
}
