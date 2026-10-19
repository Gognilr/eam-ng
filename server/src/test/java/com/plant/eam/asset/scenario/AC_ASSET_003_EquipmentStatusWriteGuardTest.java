package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.asset.app.EquipmentStatusWriteGuard;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-003 状态写前置真实IAM/WRITE/版本锁；无状态修改HTTP或业务流转验收")
class AC_ASSET_003_EquipmentStatusWriteGuardTest extends AuthzScenarioSupport {
    @Autowired EquipmentStatusWriteGuard guard;

    void permission(DemoUsers user) {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:status')",
                authorRoleId(user));
    }

    void grant(DemoUsers user, String access, String domain, String specialty) {
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY[?]::varchar(32)[],'SPECIFIED',ARRAY[?]::varchar(32)[],0)",
                UUID.randomUUID(),
                authorRoleId(user),
                access,
                specialty,
                domain);
    }

    UUID equipment(String domain, String specialty) {
        UUID classId = UUID.randomUUID(), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'写入前置测试分类',?,?)",
                classId,
                "/" + classId + "/",
                classId.toString(),
                domain,
                specialty);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,version) values(?,'EQ0000001','测试设备',?,?,?,'RUNNING',3)",
                id,
                classId,
                specialty,
                domain);
        return id;
    }

    void identify(MockHttpSession session) {
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void locksSameGrantWithTrustedStatusPermissionAndVersion() throws Exception {
        var user = createDemoUsers();
        permission(user);
        grant(user, "WRITE", "D-A", "S-A");
        UUID id = equipment("D-A", "S-A");
        identify(login(user.authorUsername(), user.authorPassword()));
        var locked = guard.lock(id, 3);
        assertThat(locked).isNotNull();
        assertThat(locked.actorId()).isEqualTo(user.authorUserId());
        assertThat(locked.equipment().id()).isEqualTo(id);
        assertThat(locked.equipment().version()).isEqualTo(3);
        assertThat(locked.equipment().useStatus()).isEqualTo("RUNNING");
    }

    @Test
    void readGrantCannotReplaceWriteGrant() throws Exception {
        var user = createDemoUsers();
        permission(user);
        grant(user, "READ", "D-A", "S-A");
        UUID id = equipment("D-A", "S-A");
        identify(login(user.authorUsername(), user.authorPassword()));
        assertThatThrownBy(() -> guard.lock(id, 3))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
    }

    @Test
    void writeDimensionsCannotBeCombinedAcrossGrants() throws Exception {
        var user = createDemoUsers();
        permission(user);
        grant(user, "WRITE", "D-A", "S-A");
        grant(user, "WRITE", "D-B", "S-B");
        UUID id = equipment("D-A", "S-B");
        identify(login(user.authorUsername(), user.authorPassword()));
        assertThatThrownBy(() -> guard.lock(id, 3))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
    }

    @Test
    void staleOrMissingVersionCannotChangeEquipment() throws Exception {
        var user = createDemoUsers();
        permission(user);
        grant(user, "WRITE", "D-A", "S-A");
        UUID id = equipment("D-A", "S-A");
        identify(login(user.authorUsername(), user.authorPassword()));
        assertThatThrownBy(() -> guard.lock(id, 2))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(409));
        assertThatThrownBy(() -> guard.lock(id, null))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(400));
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                id))
                .isEqualTo(3);
    }

    @Test
    void requiresCurrentPermissionAndTrustedIdentity() throws Exception {
        var user = createDemoUsers();
        grant(user, "WRITE", "D-A", "S-A");
        UUID id = equipment("D-A", "S-A");
        identify(login(user.authorUsername(), user.authorPassword()));
        assertThatThrownBy(() -> guard.lock(id, 3))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> guard.lock(id, 3))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(401));
    }

    @Test
    void realScopeManagementRevokesStatusWriteInSameSession() throws Exception {
        var user = createDemoUsers();
        permission(user);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'sys:role:edit')",
                authorRoleId(user));
        grant(user, "WRITE", "D-A", "S-A");
        UUID id = equipment("D-A", "S-A");
        var session = login(user.authorUsername(), user.authorPassword());
        identify(session);
        assertThat(guard.lock(id, 3)).isNotNull();
        UUID rule =
                authzJdbc.queryForObject(
                        "select id from sys.auth_scope_rule where role_id=? and doc_types @> ARRAY['EQUIPMENT']::varchar(40)[]",
                        UUID.class,
                        authorRoleId(user));
        mockMvc.perform(
                        delete(
                                        "/api/v1/authz/roles/{id}/scope-rules/{rule}",
                                        authorRoleId(user),
                                        rule)
                                .param("version", "0")
                                .session(session)
                                .with(csrf()))
                .andExpect(status().isNoContent());
        identify(session);
        assertThatThrownBy(() -> guard.lock(id, 3))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
    }

    EquipmentStatusWriteGuard.LockedEquipment saveLock(String kind, UUID id, Integer version) {
        return "edit".equals(kind)
                ? guard.lockForEdit(id, version)
                : guard.lockForRecord(id, version);
    }

    @ParameterizedTest
    @ValueSource(strings = {"edit", "record"})
    void maintenanceLocksRequireTheirOwnPermissionAndParentVersion(String kind) throws Exception {
        var user = createDemoUsers();
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                authorRoleId(user),
                "asset:equipment:" + kind);
        grant(user, "WRITE", "D-A", "S-A");
        UUID id = equipment("D-A", "S-A");
        identify(login(user.authorUsername(), user.authorPassword()));
        var locked = saveLock(kind, id, 3);
        assertThat(locked).isNotNull();
        assertThat(locked.actorId()).isEqualTo(user.authorUserId());
        assertThat(locked.equipment().version()).isEqualTo(3);
        assertThatThrownBy(() -> saveLock(kind, id, null))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(400));
        assertThatThrownBy(() -> saveLock(kind, id, 4))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(409));
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                id))
                .isEqualTo(3);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_event where equipment_id=?",
                                Long.class,
                                id))
                .isZero();
    }

    @ParameterizedTest
    @CsvSource({
        "edit,false,WRITE,403",
        "record,false,WRITE,403",
        "edit,true,READ,404",
        "record,true,READ,404"
    })
    void statusPermissionOrReadScopeCannotAuthorizeMaintenance(
            String kind, boolean own, String access, int expected) throws Exception {
        var user = createDemoUsers();
        permission(user);
        if (own)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    authorRoleId(user),
                    "asset:equipment:" + kind);
        grant(user, access, "D-A", "S-A");
        UUID id = equipment("D-A", "S-A");
        identify(login(user.authorUsername(), user.authorPassword()));
        assertThatThrownBy(() -> saveLock(kind, id, 3))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(expected));
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                id))
                .isEqualTo(3);
    }
}
