package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doAnswer;

import com.plant.eam.asset.api.EquipmentApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-003 设备事实原参数/实时范围；真实IAM与嵌入PG，非规则联调")
class AC_ASSET_003_EquipmentFactsTest extends AuthzScenarioSupport {
    @Autowired EquipmentApi equipments;

    @MockitoSpyBean(name = "equipmentQueryService")
    EquipmentApi observedEquipment;

    UUID id, oldVersion;

    DemoUsers fixture(boolean permission) throws Exception {
        var user = createDemoUsers();
        if (permission)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:view')",
                    authorRoleId(user));
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'READ',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                authorRoleId(user));
        UUID classification = UUID.randomUUID(), template = UUID.randomUUID();
        id = UUID.randomUUID();
        oldVersion = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'事实测试分类','D-A','S-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,?,'旧事实模板','EQUIP_CLASS',?,false)",
                template,
                template.toString(),
                classification.toString());
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'RETIRED',cast(? as jsonb))",
                oldVersion,
                template,
                "{\"fields\":[]}");
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,tech_status,criticality,special_equipment,usage_blocked,attrs,attr_version_id,version) values(?,'EQ0000001','事实测试设备',?,'S-A','D-A','SCRAPPED','BAD','A',true,true,cast(? as jsonb),?,4)",
                id,
                classification,
                "{\"designPressure\":{\"shell\":1.6,\"tube\":2.5},\"historicOnly\":12}",
                oldVersion);
        var session = login(user.authorUsername(), user.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        return user;
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    UUID groupFixture() throws Exception {
        fixture(true);
        UUID group = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.position_group(id,code,name) values(?,?,'同组测试')",
                group,
                group.toString());
        for (int i = 0; i < 4; i++) {
            UUID location = UUID.randomUUID();
            authzJdbc.update(
                    "insert into asset.location(id,path,depth,node_type,code,tag_no,name,position_group_id,status) values(?,?,1,'TAG',?,?,'同组位号',?,'DISABLED')",
                    location,
                    "/" + location + "/",
                    "GROUP" + i,
                    "GROUP-" + i,
                    group);
            if (i == 0)
                authzJdbc.update(
                        "update asset.equipment set location_id=? where id=?", location, id);
            else
                authzJdbc.update(
                        "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,location_id) select ?,?,'组内设备',class_id,specialty_code,?,'SCRAPPED',? from asset.equipment where id=?",
                        UUID.randomUUID(),
                        "EQ000000" + (i == 3 ? 9 : 4 - i),
                        i == 3 ? "D-B" : "D-A",
                        location,
                        id);
        }
        return group;
    }

    @Test
    @DisplayName("AC-ASSET-003 同组保留历史状态、过滤跨域、排序且返回不可变")
    void sameGroupReturnsScopedOtherEquipmentInOrder() throws Exception {
        groupFixture();
        var result = equipments.sameGroup(id);
        assertThat(result).extracting(r -> r.equipCode()).containsExactly("EQ0000002", "EQ0000003");
        assertThat(result)
                .allSatisfy(
                        r -> {
                            assertThat(r.id()).isNotEqualTo(id);
                            assertThat(r.useStatus()).isEqualTo("SCRAPPED");
                        });
        assertThatThrownBy(() -> result.clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("AC-ASSET-003 无安装或无组为空，缺对象和源范围外拒绝")
    void sameGroupEmptyAndSourceBoundaries() throws Exception {
        groupFixture();
        authzJdbc.update(
                "update asset.location set position_group_id=null where id=(select location_id from asset.equipment where id=?)",
                id);
        assertThat(equipments.sameGroup(id)).isEmpty();
        authzJdbc.update("update asset.equipment set location_id=null where id=?", id);
        assertThat(equipments.sameGroup(id)).isEmpty();
        assertThatThrownBy(() -> equipments.sameGroup(UUID.randomUUID()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
        authzJdbc.update("update asset.equipment set domain_code='D-B' where id=?", id);
        assertThatThrownBy(() -> equipments.sameGroup(id))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
    }

    @Test
    @DisplayName("AC-ASSET-003 同组读取缺权限或可信身份拒绝")
    void sameGroupRequiresTrustedIdentityAndPermission() throws Exception {
        fixture(false);
        assertThatThrownBy(() -> equipments.sameGroup(id))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> equipments.sameGroup(id))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(401));
    }

    @ParameterizedTest
    @ValueSource(strings = {"GROUP", "MEMBER", "PERMISSION", "ACTOR"})
    @DisplayName("AC-ASSET-003 同组读取间变组、成员变化、撤权和身份切换拒绝；受控回调")
    void sameGroupRechecksReadBetweenChanges(String change) throws Exception {
        groupFixture();
        EquipmentApi target =
                org.springframework.test.util.AopTestUtils.getUltimateTargetObject(
                        observedEquipment);
        var calls = new AtomicInteger();
        doAnswer(
                        call -> {
                            Object result = call.callRealMethod();
                            if (calls.incrementAndGet() == 2) {
                                switch (change) {
                                    case "GROUP" ->
                                            authzJdbc.update(
                                                    "update asset.location set position_group_id=null where id=(select location_id from asset.equipment where id=?)",
                                                    id);
                                    case "MEMBER" ->
                                            authzJdbc.update(
                                                    "update asset.equipment set name='读取间变更' where equip_code='EQ0000003'");
                                    case "PERMISSION" ->
                                            authzJdbc.update(
                                                    "delete from sys.auth_role_permission where permission_code='asset:equipment:view'");
                                    case "ACTOR" -> {
                                        var other =
                                                new UserPrincipal(
                                                        UUID.randomUUID(),
                                                        null,
                                                        null,
                                                        "受控身份切换",
                                                        false,
                                                        List.of());
                                        SecurityContextHolder.getContext()
                                                .setAuthentication(
                                                        new UsernamePasswordAuthenticationToken(
                                                                other, "", other.getAuthorities()));
                                    }
                                    default -> throw new AssertionError(change);
                                }
                            }
                            return result;
                        })
                .when(target)
                .get(org.mockito.ArgumentMatchers.any(UUID.class));
        assertThatThrownBy(() -> equipments.sameGroup(id))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e ->
                                assertThat(e.status().value())
                                        .isEqualTo(
                                                "PERMISSION".equals(change)
                                                                || "ACTOR".equals(change)
                                                        ? 403
                                                        : 404));
    }

    @Test
    void returnsStoredFactsAndRetiredParametersWithoutApplyingCurrentTemplate() throws Exception {
        fixture(true);
        var result = equipments.facts(id);
        assertThat(result).isNotNull();
        assertThat(result.id()).isEqualTo(id);
        assertThat(result.criticality()).isEqualTo("A");
        assertThat(result.useStatus()).isEqualTo("SCRAPPED");
        assertThat(result.techStatus()).isEqualTo("BAD");
        assertThat(result.specialEquipment()).isTrue();
        assertThat(result.usageBlocked()).isTrue();
        assertThat(result.version()).isEqualTo(4);
        assertThat(result.attrVersionId()).isEqualTo(oldVersion);
        assertThat(result.attr().path("historicOnly").intValue()).isEqualTo(12);
        var input = result.attr();
        ((tools.jackson.databind.node.ObjectNode) input.path("designPressure")).put("shell", 99);
        assertThat(result.attr().path("designPressure").path("shell").decimalValue())
                .isEqualByComparingTo("1.6");
        assertThat(equipments.facts(id).attr()).isEqualTo(result.attr());
    }

    @Test
    void missingPermissionOrIdentityCannotReadParameters() throws Exception {
        fixture(false);
        assertThatThrownBy(() -> equipments.facts(id))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(403));
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> equipments.facts(id))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(401));
    }

    @Test
    void outsideScopeOrMissingEquipmentIsNotFound() throws Exception {
        fixture(true);
        authzJdbc.update("update asset.equipment set domain_code='D-B' where id=?", id);
        assertThatThrownBy(() -> equipments.facts(id))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(404));
        assertThatThrownBy(() -> equipments.facts(UUID.randomUUID()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(404));
    }

    @Test
    void absentParametersRemainNullWithoutFillingDefaults() throws Exception {
        fixture(true);
        authzJdbc.update(
                "update asset.equipment set attrs=null,attr_version_id=null where id=?", id);
        var result = equipments.facts(id);
        assertThat(result.attr()).isNull();
        assertThat(result.attrVersionId()).isNull();
        assertThat(result.version()).isEqualTo(4);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PARAMETERS", "ACTOR"})
    void readBetweenCallbacksCannotReturnChangedParametersOrAnotherIdentity(String change)
            throws Exception {
        fixture(true);
        EquipmentApi target =
                org.springframework.test.util.AopTestUtils.getUltimateTargetObject(
                        observedEquipment);
        var calls = new AtomicInteger();
        doAnswer(
                        call -> {
                            Object result = call.callRealMethod();
                            if (calls.incrementAndGet() == 2) {
                                if ("PARAMETERS".equals(change))
                                    authzJdbc.update(
                                            "update asset.equipment set attrs=cast(? as jsonb) where id=?",
                                            "{\"historicOnly\":99}",
                                            id);
                                else {
                                    var other =
                                            new UserPrincipal(
                                                    UUID.randomUUID(),
                                                    null,
                                                    null,
                                                    "受控身份切换",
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
        assertThatThrownBy(() -> equipments.facts(id))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error ->
                                assertThat(error.status().value())
                                        .isEqualTo("PARAMETERS".equals(change) ? 404 : 403));
    }
}
