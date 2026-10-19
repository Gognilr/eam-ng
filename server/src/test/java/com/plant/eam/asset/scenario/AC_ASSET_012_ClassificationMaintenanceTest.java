package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.support.ClassificationCatalogFixtures;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-012 分类名称排序维护，真实IAM/authz与嵌入PG")
class AC_ASSET_012_ClassificationMaintenanceTest extends AuthzScenarioSupport {
    record Fixture(UUID id, UUID foreign, UUID role, MockHttpSession session) {}

    Fixture fixture(boolean write) throws Exception {
        var user = createDemoUsers();
        UUID role = authorRoleId(user);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:view'),(?,'asset:class:edit')",
                role,
                role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S']::varchar(32)[],'SPECIFIED',ARRAY['D']::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                write ? "WRITE" : "READ");
        UUID id = classification("D"), foreign = classification("OTHER");
        return new Fixture(id, foreign, role, login(user.authorUsername(), user.authorPassword()));
    }

    UUID classification(String domain) {
        ClassificationCatalogFixtures.enable(authzJdbc, domain, "S");
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code,tag_prefix,force_criticality,default_se_kind,sort) values(?,?,1,?,'原名称',?,'S','P','A','BOILER',2)",
                id,
                "/" + id + "/",
                id.toString(),
                domain);
        return id;
    }

    String url(UUID id) {
        return "/api/v1/asset/classes/" + id;
    }

    String body(int version) {
        return "{\"version\":" + version + ",\"name\":\"维护名称\",\"sort\":-4}";
    }

    long auditCount(UUID id) {
        return authzJdbc.queryForObject(
                "select count(*) from sys.aud_log where action='asset.class.update' and doc_id=?",
                Long.class,
                id);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void updatesNameAndSortPreservingStructureAndPolicyWithAudit(int level) throws Exception {
        var f = fixture(true);
        for (int childLevel = 2; childLevel <= level; childLevel++) {
            UUID next = UUID.randomUUID();
            authzJdbc.update(
                    "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code,tag_prefix,force_criticality,default_se_kind,sort) select ?,id,path || ?,?,?,'原名称',domain_code,specialty_code,'P','A','BOILER',2 from asset.equip_class where id=?",
                    next,
                    next + "/",
                    childLevel,
                    next.toString(),
                    f.id());
            f = new Fixture(next, f.foreign(), f.role(), f.session());
        }
        var before = authzJdbc.queryForMap("select * from asset.equip_class where id=?", f.id());
        mockMvc.perform(
                        put(url(f.id()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(0)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.name").value("维护名称"))
                .andExpect(jsonPath("$.sort").value(-4))
                .andExpect(jsonPath("$.availableActions[?(@.code == 'edit')]").isNotEmpty());
        var after = authzJdbc.queryForMap("select * from asset.equip_class where id=?", f.id());
        for (String field :
                new String[] {
                    "id",
                    "parent_id",
                    "path",
                    "level",
                    "code",
                    "domain_code",
                    "specialty_code",
                    "tag_prefix",
                    "force_criticality",
                    "default_se_kind",
                    "enabled"
                }) assertThat(after.get(field)).as(field).isEqualTo(before.get(field));
        assertThat(auditCount(f.id())).isEqualTo(1);
        String detail =
                authzJdbc.queryForObject(
                        "select detail::text from sys.aud_log where action='asset.class.update' and doc_id=?",
                        String.class,
                        f.id());
        assertThat(detail).contains("原名称", "维护名称", "before", "after");
    }

    @Test
    void staleVersionDoesNotOverwriteOrAppendAudit() throws Exception {
        var f = fixture(true);
        mockMvc.perform(
                        put(url(f.id()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(0)))
                .andExpect(status().isOk());
        mockMvc.perform(
                        put(url(f.id()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(0)))
                .andExpect(status().isConflict());
        assertThat(auditCount(f.id())).isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equip_class where id=?",
                                Integer.class,
                                f.id()))
                .isEqualTo(1);
    }

    @Test
    void readScopeDoesNotAuthorizeMetadataWrite() throws Exception {
        var f = fixture(false);
        mockMvc.perform(get(url(f.id())).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions").isEmpty());
        mockMvc.perform(
                        put(url(f.id()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(0)))
                .andExpect(status().isNotFound());
        assertThat(auditCount(f.id())).isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equip_class where id=?",
                                Integer.class,
                                f.id()))
                .isZero();
    }

    @Test
    void foreignMissingAndInvalidRequestsHaveNoSideEffects() throws Exception {
        var f = fixture(true);
        for (UUID id : new UUID[] {f.foreign(), UUID.randomUUID()})
            mockMvc.perform(
                            put(url(id))
                                    .session(f.session())
                                    .with(csrf())
                                    .contentType("application/json")
                                    .content(body(0)))
                    .andExpect(status().isNotFound());
        for (String request :
                new String[] {
                    "{\"name\":\"名称\",\"sort\":0}",
                    "{\"version\":-1,\"name\":\"名称\",\"sort\":0}",
                    "{\"version\":0,\"name\":\"名称\"}",
                    "{\"version\":0,\"name\":\" \" ,\"sort\":0}",
                    body(0).replace("}", ",\"code\":\"改编码\"}")
                })
            mockMvc.perform(
                            put(url(f.id()))
                                    .session(f.session())
                                    .with(csrf())
                                    .contentType("application/json")
                                    .content(request))
                    .andExpect(status().isBadRequest());
        assertThat(auditCount(f.id())).isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equip_class where id=?",
                                Integer.class,
                                f.id()))
                .isZero();
    }

    @Test
    void disabledClassificationCanCorrectMetadataWithoutEnabling() throws Exception {
        var f = fixture(true);
        authzJdbc.update("update asset.equip_class set enabled=false where id=?", f.id());
        mockMvc.perform(
                        put(url(f.id()))
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(0)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
        assertThat(auditCount(f.id())).isEqualTo(1);
    }
}
