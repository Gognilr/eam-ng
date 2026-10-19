package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-012 多专业根、分类创建与继承，真实IAM/authz及嵌入PG")
class AC_ASSET_012_ClassificationCreateTest extends AuthzScenarioSupport {
    MockHttpSession session(boolean write) throws Exception {
        var u = createDemoUsers();
        UUID role = authorRoleId(u);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:view'),(?,'asset:class:edit')",
                role,
                role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,domain_codes,version) values(?,?,?,ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','ALL','SPECIFIED',ARRAY['PRODUCTION']::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                write ? "WRITE" : "READ");
        return login(u.authorUsername(), u.authorPassword());
    }

    String body(UUID parent, String extra) {
        return "{\"name\":\"新分类\",\"sort\":0"
                + (parent == null
                        ? ",\"domainCode\":\"PRODUCTION\",\"specialtyCode\":\"MECH\""
                        : ",\"parentId\":\"" + parent + "\"")
                + extra
                + "}";
    }

    UUID create(MockHttpSession s, UUID parent) throws Exception {
        String json =
                mockMvc.perform(
                                post("/api/v1/asset/classes")
                                        .session(s)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(body(parent, "")))
                        .andExpect(status().isCreated())
                        .andExpect(header().exists("Location"))
                        .andExpect(jsonPath("$.version").value(0))
                        .andExpect(jsonPath("$.domainCode").value("PRODUCTION"))
                        .andExpect(jsonPath("$.specialtyCode").value("MECH"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var node = objectMapper.readTree(json);
        UUID id = UUID.fromString(node.get("id").asText());
        assertThat(node.get("code").asText()).isEqualTo("CLASS_" + id.toString().replace("-", ""));
        return id;
    }

    @Test
    void createsMultipleRootsAndThreeLevelsWithoutSingleRootPointer() throws Exception {
        var s = session(true);
        UUID root = create(s, null);
        mockMvc.perform(
                        post("/api/v1/asset/classes")
                                .session(s)
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(null, "").replace("MECH", "ELEC")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.domainCode").value("PRODUCTION"))
                .andExpect(jsonPath("$.specialtyCode").value("ELEC"));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(distinct specialty_code) from asset.equip_class where parent_id is null and domain_code='PRODUCTION'",
                                Long.class))
                .isEqualTo(2);
        UUID middle = create(s, root), leaf = create(s, middle);
        mockMvc.perform(
                        post("/api/v1/asset/classes")
                                .session(s)
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(leaf, "")))
                .andExpect(status().isUnprocessableEntity());
        assertThat(
                        authzJdbc.queryForObject(
                                "select path from asset.equip_class where id=?",
                                String.class,
                                leaf))
                .isEqualTo("/" + root + "/" + middle + "/" + leaf + "/");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.class.create'",
                                Long.class))
                .isEqualTo(4);
    }

    @Test
    void rejectsStoppedAncestorUnknownFieldsAndMismatchedInheritanceWithoutWrites()
            throws Exception {
        var s = session(true);
        UUID root = create(s, null), middle = create(s, root);
        authzJdbc.update("update asset.equip_class set enabled=false where id=?", root);
        mockMvc.perform(
                        post("/api/v1/asset/classes")
                                .session(s)
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(middle, "")))
                .andExpect(status().isConflict());
        mockMvc.perform(
                        post("/api/v1/asset/classes")
                                .session(s)
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(null, ",\"code\":\"CLIENT\"")))
                .andExpect(status().isBadRequest());
        authzJdbc.update("update asset.equip_class set enabled=true where id=?", root);
        mockMvc.perform(
                        post("/api/v1/asset/classes")
                                .session(s)
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(middle, ",\"domainCode\":\"IT\"")))
                .andExpect(status().isUnprocessableEntity());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equip_class where parent_id=?",
                                Long.class,
                                middle))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.class.create'",
                                Long.class))
                .isEqualTo(2);
    }

    @Test
    void stoppedDomainAndMissingSpecialtyRejectNewRootWithoutSideEffects() throws Exception {
        var s = session(true);
        authzJdbc.update("update asset.asset_domain set enabled=false where code='PRODUCTION'");
        mockMvc.perform(
                        post("/api/v1/asset/classes")
                                .session(s)
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(null, "")))
                .andExpect(status().isUnprocessableEntity());
        authzJdbc.update("update asset.asset_domain set enabled=true where code='PRODUCTION'");
        mockMvc.perform(
                        post("/api/v1/asset/classes")
                                .session(s)
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(null, "").replace("MECH", "MISSING")))
                .andExpect(status().isUnprocessableEntity());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.class.create'",
                                Long.class))
                .isZero();
    }

    @Test
    void readOnlyGrantCannotCreateRoot() throws Exception {
        var s = session(false);
        mockMvc.perform(
                        post("/api/v1/asset/classes")
                                .session(s)
                                .with(csrf())
                                .contentType("application/json")
                                .content(body(null, "")))
                .andExpect(status().isNotFound());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.class.create'",
                                Long.class))
                .isZero();
    }
}
