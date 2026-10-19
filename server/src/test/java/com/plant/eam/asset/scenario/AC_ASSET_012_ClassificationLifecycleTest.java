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
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-012 分类自身启停保留子树，祖先阻止新引用，真实IAM/authz与嵌入PG")
class AC_ASSET_012_ClassificationLifecycleTest extends AuthzScenarioSupport {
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

    UUID child(UUID parent, int level) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) select ?,id,path || ?,?,?,'子类',domain_code,specialty_code from asset.equip_class where id=?",
                id,
                id + "/",
                level,
                id.toString(),
                parent);
        return id;
    }

    void action(Fixture f, UUID id, String action, int version, int expected) throws Exception {
        mockMvc.perform(
                        post(url(id) + "/actions/" + action)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":" + version + ",\"reason\":\"分类维护\"}"))
                .andExpect(status().is(expected));
    }

    @Test
    @DisplayName("AC-ASSET-012 分类启停拒绝客户端额外参数且状态版本审计不变")
    void rejectsUnknownStatusFieldsWithoutWrites() throws Exception {
        var f = fixture(true);
        long audits = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        for (String action : new String[] {"disable", "enable"}) {
            boolean enabled = action.equals("disable");
            authzJdbc.update("update asset.equip_class set enabled=? where id=?", enabled, f.id());
            mockMvc.perform(
                            post(url(f.id()) + "/actions/" + action)
                                    .session(f.session())
                                    .with(csrf())
                                    .contentType("application/json")
                                    .content(
                                            "{\"version\":0,\"reason\":\"维护\",\"operatorId\":\"客户端声明\",\"enabled\":true}"))
                    .andExpect(status().isBadRequest());
            assertThat(
                            authzJdbc.queryForObject(
                                    "select enabled=? and version=0 from asset.equip_class where id=?",
                                    Boolean.class,
                                    enabled,
                                    f.id()))
                    .isTrue();
            assertThat(authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class))
                    .isEqualTo(audits);
        }
    }

    @Test
    void ancestorDisablePreservesDescendantsAndBlocksNewPartThenRestore() throws Exception {
        var f = fixture(true);
        UUID middle = child(f.id(), 2), leaf = child(middle, 3), part = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.class_part(id,class_id,code,name) values(?,?,'OLD','历史部位')",
                part,
                leaf);
        action(f, f.id(), "disable", 0, 200);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equip_class where id in (?,?) and enabled and version=0",
                                Long.class,
                                middle,
                                leaf))
                .isEqualTo(2);
        assertThat(
                        authzJdbc.queryForObject(
                                "select enabled from asset.class_part where id=?",
                                Boolean.class,
                                part))
                .isTrue();
        mockMvc.perform(get(url(leaf) + "/parts").session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("OLD"));
        String payload = "{\"code\":\"NEW\",\"name\":\"新部位\",\"sort\":0}";
        mockMvc.perform(
                        post(url(leaf) + "/parts")
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(payload))
                .andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.class_part where class_id=?",
                                Long.class,
                                leaf))
                .isEqualTo(1);
        action(f, f.id(), "enable", 1, 200);
        mockMvc.perform(
                        post(url(leaf) + "/parts")
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(payload))
                .andExpect(status().isCreated());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action in ('asset.class.disable','asset.class.enable')",
                                Long.class,
                                f.id()))
                .isEqualTo(2);
    }

    @Test
    void disabledAncestorBlocksEnableAndAvailableActionsUntilRestored() throws Exception {
        var f = fixture(true);
        UUID middle = child(f.id(), 2), leaf = child(middle, 3);
        action(f, leaf, "disable", 0, 200);
        action(f, f.id(), "disable", 0, 200);
        action(f, leaf, "enable", 1, 409);
        mockMvc.perform(get(url(leaf)).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'enable')]").isEmpty())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'edit')]").isNotEmpty());
        action(f, f.id(), "enable", 1, 200);
        action(f, leaf, "enable", 1, 200);
        action(f, leaf, "enable", 2, 409);
        action(f, leaf, "disable", 1, 409);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equip_class where id=?",
                                Integer.class,
                                leaf))
                .isEqualTo(2);
    }

    @Test
    void readScopeForeignAndInvalidStatusRequestsCannotWrite() throws Exception {
        var f = fixture(false);
        action(f, f.id(), "disable", 0, 404);
        action(f, f.foreign(), "disable", 0, 404);
        mockMvc.perform(
                        post(url(f.id()) + "/actions/disable")
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\" \"}"))
                .andExpect(status().isBadRequest());
        assertThat(
                        authzJdbc.queryForObject(
                                "select enabled from asset.equip_class where id=?",
                                Boolean.class,
                                f.id()))
                .isTrue();
    }

    @Test
    void stoppedAncestorBlocksPartEnableButKeepsHistoryAndAllowsCorrection() throws Exception {
        var f = fixture(true);
        UUID middle = child(f.id(), 2), leaf = child(middle, 3), part = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.class_part(id,class_id,code,name,enabled) values(?,?,'OFF','停用部位',false)",
                part,
                leaf);
        action(f, f.id(), "disable", 0, 200);
        String base = url(leaf) + "/parts/" + part;
        mockMvc.perform(get(base).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'enable')]").isEmpty());
        mockMvc.perform(
                        post(base + "/actions/enable")
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"启用\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(
                        put(base)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"name\":\"纠正名称\",\"sort\":0}"))
                .andExpect(status().isOk());
        assertThat(
                        authzJdbc.queryForObject(
                                "select enabled from asset.class_part where id=?",
                                Boolean.class,
                                part))
                .isFalse();
    }
}
