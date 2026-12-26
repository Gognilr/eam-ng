package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doAnswer;

import com.plant.eam.asset.api.EquipmentApi;
import com.plant.eam.asset.api.EquipmentHistoryApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.ObjectNode;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-003 安装履历原历史读取；真实IAM/嵌入PG，非拆装业务验收")
class AC_ASSET_003_EquipmentInstallationReadTest extends AuthzScenarioSupport {
    @Autowired EquipmentHistoryApi history;

    @MockitoSpyBean(name = "equipmentQueryService")
    EquipmentApi observedEquipment;

    UUID id, location, first, second;

    void fixture(boolean permission) throws Exception {
        var user = createDemoUsers();
        if (permission)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:view')",
                    authorRoleId(user));
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'READ',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                authorRoleId(user));
        UUID classification = UUID.randomUUID();
        id = UUID.randomUUID();
        location = UUID.randomUUID();
        first = UUID.fromString("00000000-0000-0000-0000-000000000002");
        second = UUID.fromString("00000000-0000-0000-0000-000000000001");
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'安装历史分类','D-A','S-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,tag_no,name,status) values(?,?,1,'TAG','OLD-TAG','OLD-TAG','历史位号','DISABLED')",
                location,
                "/" + location + "/");
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,'EQ0000001','已报废未安装设备',?,'S-A','D-A','SCRAPPED')",
                id,
                classification);
        for (UUID row : new UUID[] {first, second})
            authzJdbc.update(
                    "insert into asset.install_hist(id,equipment_id,location_id,installed_at,removed_at,install_source,remove_source) values(?,?,?,'2026-01-01T00:00:00Z',?::timestamptz,cast(? as jsonb),cast(? as jsonb))",
                    row,
                    id,
                    location,
                    row.equals(first) ? null : "2026-02-01T00:00:00Z",
                    "{\"docType\":\"EQUIP_CHANGE\",\"legacy\":7}",
                    row.equals(first) ? null : "{\"docType\":\"EQUIP_CHANGE\",\"legacy\":8}");
        var session = login(user.authorUsername(), user.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SOURCE", "ACTOR"})
    @DisplayName("AC-ASSET-003 原来源读取间改变或可信主体切换拒绝；受控回调")
    void readBetweenHistoryOrIdentityChangesIsRejected(String change) throws Exception {
        fixture(true);
        EquipmentApi target =
                org.springframework.test.util.AopTestUtils.getUltimateTargetObject(
                        observedEquipment);
        var calls = new AtomicInteger();
        doAnswer(
                        call -> {
                            Object result = call.callRealMethod();
                            if (calls.incrementAndGet() == 3) {
                                if ("SOURCE".equals(change))
                                    authzJdbc.update(
                                            "update asset.install_hist set install_source=cast(? as jsonb) where id=?",
                                            "{\"legacy\":99}",
                                            first);
                                else {
                                    var other =
                                            new UserPrincipal(
                                                    UUID.randomUUID(),
                                                    null,
                                                    null,
                                                    "受控主体切换",
                                                    false,
                                                    List.of());
                                    SecurityContextHolder.getContext()
                                            .setAuthentication(
                                                    new UsernamePasswordAuthenticationToken(
                                                            other, "", other.getAuthorities()));
                                }
                            }
                            return result;
                        })
                .when(target)
                .get(id);
        assertThatThrownBy(() -> history.installations(id, 1, 20))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e ->
                                assertThat(e.status().value())
                                        .isEqualTo("SOURCE".equals(change) ? 404 : 403));
    }

    @Test
    @DisplayName("AC-ASSET-003 同时读取未拆/已拆、固定顺序分页、原来源深复制")
    void storedInstallationsArePagedAndImmutable() throws Exception {
        fixture(true);
        var result = history.installations(id, 1, 1);
        assertThat(result.total()).isEqualTo(2);
        var row = result.items().getFirst();
        assertThat(row.id()).isEqualTo(first);
        assertThat(row.locationId()).isEqualTo(location);
        assertThat(row.equipmentId()).isEqualTo(id);
        assertThat(row.removedAt()).isNull();
        assertThat(row.removeSource()).isNull();
        assertThat(row.createdAt()).isNotNull();
        ((ObjectNode) row.installSource()).put("legacy", 99);
        assertThat(row.installSource().path("legacy").intValue()).isEqualTo(7);
        assertThatThrownBy(() -> result.items().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        var next = history.installations(id, 2, 1).items().getFirst();
        assertThat(next.id()).isEqualTo(second);
        assertThat(next.removedAt()).isNotNull();
        assertThat(next.removeSource().path("legacy").intValue()).isEqualTo(8);
        assertThat(history.installations(id, 3, 1).items()).isEmpty();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    @DisplayName("AC-ASSET-003 安装历史缺身份/权限、父范围外或不存在拒绝")
    void sourceScopeAndTrustedIdentityAreMandatory() throws Exception {
        fixture(false);
        assertThatThrownBy(() -> history.installations(id, 1, 20))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> history.installations(id, 1, 20))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(401));
    }

    @Test
    @DisplayName("AC-ASSET-003 历史严格按父设备范围并校验分页")
    void outsideMissingAndPaginationBoundaries() throws Exception {
        fixture(true);
        assertThatThrownBy(() -> history.installations(id, 0, 20))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(400));
        assertThatThrownBy(() -> history.installations(id, 1, 501))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(400));
        assertThatThrownBy(() -> history.installations(UUID.randomUUID(), 1, 20))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
        authzJdbc.update("update asset.equipment set domain_code='D-B' where id=?", id);
        assertThatThrownBy(() -> history.installations(id, 1, 20))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
    }

    @Autowired com.plant.eam.asset.api.EquipmentBusinessWriteApi businessEvents;

    @Test
    @DisplayName("AC-ASSET-003 V07 跨零点换装和迟到事件按发生时间定位原物")
    void installationAtEventTime() throws Exception {
        fixture(true);
        var time = java.time.OffsetDateTime.parse("2026-12-01T00:00:00+08:00");
        var next = UUID.randomUUID();
        authzJdbc.update("update asset.equipment set equip_code='EQ0000017' where id=?", id);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) select ?,'EQ0000042','接替泵',class_id,specialty_code,domain_code,'STANDBY' from asset.equipment where id=?",
                next,
                id);
        authzJdbc.update("update asset.install_hist set removed_at=? where id=?", time, first);
        authzJdbc.update(
                "insert into asset.install_hist(equipment_id,location_id,installed_at) values(?,?,?)",
                next,
                location,
                time);
        Object lookup =
                org.springframework.test.util.AopTestUtils.getUltimateTargetObject(businessEvents);
        for (var t : java.util.List.of(time.minusMinutes(1), time, time.minusMinutes(2))) {
            for (var equipment : java.util.List.of(id, next)) {
                java.util.List<tools.jackson.databind.JsonNode> found =
                        org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                                lookup, "position", equipment, t);
                if (equipment.equals(id) == t.isBefore(time)) {
                    assertThat(found).hasSize(1);
                    assertThat(found.getFirst().get("location_id").asText())
                            .isEqualTo(location.toString());
                    assertThat(found.getFirst().get("equipment_id").asText())
                            .isEqualTo(equipment.toString());
                } else assertThat(found).isEmpty();
            }
        }
        authzJdbc.update(
                "update asset.install_hist set installed_at=? where equipment_id=?",
                time.plusMinutes(1),
                next);
        for (var equipment : java.util.List.of(id, next)) {
            java.util.List<?> gap =
                    org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                            lookup, "position", equipment, time);
            assertThat(gap).isEmpty();
        }
    }
}
