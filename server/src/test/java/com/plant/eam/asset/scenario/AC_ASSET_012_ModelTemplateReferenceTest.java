package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.asset.support.ClassificationCatalogFixtures;
import com.plant.eam.attr.api.ClassTemplateReferenceApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.*;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-012 型号模板引用事务与适用性，真实IAM上下文/嵌入PG；不含型号参数写入")
class AC_ASSET_012_ModelTemplateReferenceTest extends AuthzScenarioSupport {
    @Autowired(required = false)
    ClassTemplateReferenceApi references;

    @Autowired javax.sql.DataSource dataSource;

    record Fixture(UUID root, UUID leaf, UUID role, MockHttpSession session) {}

    Fixture fixture(String access) throws Exception {
        ClassificationCatalogFixtures.enable(authzJdbc, "D", "S");
        assertThat(references).as("attr拥有的模板引用API必须存在").isNotNull();
        var user = createDemoUsers();
        UUID role = authorRoleId(user),
                root = UUID.randomUUID(),
                mid = UUID.randomUUID(),
                leaf = UUID.randomUUID();
        for (String p :
                new String[] {
                    "asset:model:edit",
                    "asset:class:view",
                    "sys:attr:edit",
                    "sys:attr:publish",
                    "sys:attr:view"
                })
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    p);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,?,ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                role,
                access);
        authzJdbc.update(
                "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,null,?,1,?,'专业','D','S'),(?,?,?,2,?,'大类','D','S'),(?,?,?,3,?,'子类','D','S')",
                root,
                "/" + root + "/",
                root.toString(),
                mid,
                root,
                "/" + root + "/" + mid + "/",
                mid.toString(),
                leaf,
                mid,
                "/" + root + "/" + mid + "/" + leaf + "/",
                leaf.toString());
        return new Fixture(root, leaf, role, login(user.authorUsername(), user.authorPassword()));
    }

    void trusted(Fixture f) {
        SecurityContextHolder.setContext(
                (SecurityContext) f.session().getAttribute("SPRING_SECURITY_CONTEXT"));
    }

    UUID template(Fixture f, UUID target, boolean publish) throws Exception {
        boolean existing =
                target != null
                        && Boolean.TRUE.equals(
                                authzJdbc.queryForObject(
                                        "select exists(select 1 from asset.equip_class where id=?)",
                                        Boolean.class,
                                        target));
        if (existing)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:edit')",
                    f.role());
        String body =
                "{\"code\":\"REF_"
                        + UUID.randomUUID().toString().replace("-", "")
                        + "\",\"name\":\"引用模板\",\"targetKind\":\"EQUIP_CLASS\""
                        + (!existing ? "" : ",\"targetRef\":\"" + target + "\"")
                        + ",\"definition\":{\"fields\":[{\"code\":\"series\",\"name\":\"系列\",\"type\":\"TEXT\",\"required\":false}]}}";
        var text =
                mockMvc.perform(
                                post("/api/v1/attr/templates")
                                        .session(f.session())
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(body))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        UUID version =
                UUID.fromString(
                        objectMapper.readTree(text).get("versions").get(0).get("id").asText());
        if (existing)
            authzJdbc.update(
                    "delete from sys.auth_role_permission where role_id=? and permission_code='asset:class:edit'",
                    f.role());
        // Q-476：缺对象的旧绑定是历史拒绝夹具，不再通过新精确创建接口伪造。
        if (target != null && !existing)
            authzJdbc.update(
                    "update sys.attr_template set target_ref=? where id=?",
                    target.toString(),
                    UUID.fromString(objectMapper.readTree(text).path("id").asText()));
        if (publish)
            mockMvc.perform(
                            post("/api/v1/attr/versions/{id}/actions/publish", version)
                                    .session(f.session())
                                    .with(csrf())
                                    .contentType("application/json")
                                    .content("{\"version\":0}"))
                    .andExpect(status().isOk());
        return version;
    }

    void reject(Fixture f, UUID version, String code) {
        trusted(f);
        assertThatThrownBy(() -> references.requireCurrent(f.leaf(), version))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void acceptsCurrentGenericAndExactWithoutWritingAnything() throws Exception {
        var f = fixture("WRITE");
        UUID generic = template(f, null, true);
        trusted(f);
        var ref = references.requireCurrent(f.leaf(), generic);
        assertThat(ref.versionId()).isEqualTo(generic);
        assertThat(ref.targetRef()).isNull();
        UUID exact = template(f, f.leaf(), true);
        reject(f, generic, "ATTR-005");
        trusted(f);
        var before =
                authzJdbc.queryForMap("select * from sys.attr_template_version where id=?", exact);
        long audit = authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        ref = references.requireCurrent(f.leaf(), exact);
        assertThat(ref.versionId()).isEqualTo(exact);
        assertThat(ref.targetRef()).isEqualTo(f.leaf().toString());
        assertThat(
                        authzJdbc.queryForMap(
                                "select * from sys.attr_template_version where id=?", exact))
                .isEqualTo(before);
        assertThat(authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class))
                .isEqualTo(audit);
        assertThat(authzJdbc.queryForObject("select count(*) from asset.model", Long.class))
                .isZero();
    }

    @Test
    void rejectsDraftWrongTargetDisabledAndStaleVersion() throws Exception {
        var f = fixture("WRITE");
        UUID draft = template(f, f.leaf(), false);
        reject(f, draft, "ATTR-005");
        mockMvc.perform(
                        post("/api/v1/attr/versions/{id}/actions/publish", draft)
                                .session(f.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0}"))
                .andExpect(status().isOk());
        reject(f, UUID.randomUUID(), "ATTR-005");
        UUID wrong = template(f, UUID.randomUUID(), true);
        reject(f, wrong, "ATTR-005");
        authzJdbc.update(
                "update sys.attr_template set enabled=false where current_version_id=?", draft);
        reject(f, draft, "ATTR-005");
    }

    @Test
    void readGrantCannotAuthorizeNewReference() throws Exception {
        var f = fixture("READ");
        UUID version = template(f, null, true);
        reject(f, version, "COMMON-404");
    }

    @Test
    void disabledAncestorAndRevokedModelPermissionDenyReference() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f, null, true);
        authzJdbc.update("update asset.equip_class set enabled=false where id=?", f.root());
        reject(f, version, "ASSET-012");
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:model:edit'",
                f.role());
        reject(f, version, "COMMON-403");
    }

    @Test
    void selectedTemplateAndVersionStayLockedUntilCallerTransactionEnds() throws Exception {
        var f = fixture("WRITE");
        UUID version = template(f, f.leaf(), true);
        // Q-468：第二连接必须能看到已提交夹具，才可证明引用行锁而不是MVCC不可见。
        TestTransaction.flagForCommit();
        TestTransaction.end();
        TestTransaction.start();
        trusted(f);
        var ref = references.requireCurrent(f.leaf(), version);
        for (boolean templateRow : new boolean[] {true, false}) {
            try (var connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    String visible =
                            templateRow
                                    ? "select count(*) from sys.attr_template where id=?"
                                    : "select count(*) from sys.attr_template_version where id=?";
                    try (var statement = connection.prepareStatement(visible)) {
                        statement.setObject(1, templateRow ? ref.templateId() : version);
                        try (var found = statement.executeQuery()) {
                            assertThat(found.next()).isTrue();
                            assertThat(found.getLong(1)).isEqualTo(1);
                        }
                    }
                    try (var options = connection.createStatement()) {
                        options.execute("set local lock_timeout='150ms'");
                    }
                    String sql =
                            templateRow
                                    ? "update sys.attr_template set description=? where id=?"
                                    : "update sys.attr_template_version set change_note=? where id=?";
                    try (var statement = connection.prepareStatement(sql)) {
                        statement.setString(1, "不得穿过引用锁");
                        statement.setObject(2, templateRow ? ref.templateId() : version);
                        assertThatThrownBy(statement::executeUpdate)
                                .isInstanceOfSatisfying(
                                        java.sql.SQLException.class,
                                        e -> assertThat(e.getSQLState()).isEqualTo("55P03"));
                    }
                } finally {
                    connection.rollback();
                }
            }
        }
        TestTransaction.flagForRollback();
        TestTransaction.end();
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                for (boolean templateRow : new boolean[] {true, false}) {
                    String sql =
                            templateRow
                                    ? "update sys.attr_template set description=? where id=?"
                                    : "update sys.attr_template_version set change_note=? where id=?";
                    try (var statement = connection.prepareStatement(sql)) {
                        statement.setString(1, "释放后的受控验证");
                        statement.setObject(2, templateRow ? ref.templateId() : version);
                        assertThat(statement.executeUpdate()).isEqualTo(1);
                    }
                }
            } finally {
                connection.rollback();
            }
        }
        TestTransaction.start();
    }
}
