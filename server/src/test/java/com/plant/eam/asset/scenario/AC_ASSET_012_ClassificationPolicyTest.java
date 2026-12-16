package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.support.ClassificationCatalogFixtures;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@DemoIntegrationTest
@DisplayName("AC-ASSET-012 Q-484子类本地策略，真实IAM/HTTP/嵌入PG及受控审计回调")
class AC_ASSET_012_ClassificationPolicyTest extends AuthzScenarioSupport {
    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    record Fixture(
            UUID root,
            UUID middle,
            UUID leaf,
            UUID role,
            String domain,
            String kind,
            String childKind,
            String stoppedKind,
            MockHttpSession session) {}

    Fixture fixture(boolean write) throws Exception {
        var users = createDemoUsers();
        UUID role = authorRoleId(users);
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        String domain = "D" + suffix, specialty = "S" + suffix, kind = "K" + suffix;
        ClassificationCatalogFixtures.enable(authzJdbc, domain, specialty);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:view'),(?,'asset:class:edit')",
                role,
                role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','SPECIFIED',ARRAY[?]::varchar(32)[],'SPECIFIED',ARRAY[?]::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                write ? "WRITE" : "READ",
                specialty,
                domain);
        authzJdbc.update(
                "insert into sys.cfg_dict_type(code,name,module_code,hierarchical) values('SE_CATALOG','验收特种目录','specialty',true) on conflict(code) do nothing");
        authzJdbc.update(
                "insert into sys.cfg_dict_item(type_code,code,name,parent_code,enabled) values('SE_CATALOG',?,'验收种类',null,true),('SE_CATALOG',?,'验收类别',?,true),('SE_CATALOG',?,'停用种类',null,false)",
                kind,
                "C" + suffix,
                kind,
                "X" + suffix);
        UUID root = UUID.randomUUID(), middle = UUID.randomUUID(), leaf = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code,tag_prefix,force_criticality,default_se_kind) values(?,?,1,?,'专业根',?,?,'P','A','历史根种类')",
                root,
                "/" + root + "/",
                root.toString(),
                domain,
                specialty);
        authzJdbc.update(
                "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,2,?,'大类',?,?),(?,?,?,3,?,'子类',?,?)",
                middle,
                root,
                "/" + root + "/" + middle + "/",
                middle.toString(),
                domain,
                specialty,
                leaf,
                middle,
                "/" + root + "/" + middle + "/" + leaf + "/",
                leaf.toString(),
                domain,
                specialty);
        return new Fixture(
                root,
                middle,
                leaf,
                role,
                domain,
                kind,
                "C" + suffix,
                "X" + suffix,
                login(users.authorUsername(), users.authorPassword()));
    }

    ResultActions update(Fixture f, UUID id, String content) throws Exception {
        return mockMvc.perform(
                put("/api/v1/asset/classes/{id}", id)
                        .session(f.session())
                        .with(csrf())
                        .contentType("application/json")
                        .content(content));
    }

    String body(int version, String fields) {
        return "{\"version\":" + version + ",\"name\":\"维护子类\",\"sort\":7" + fields + "}";
    }

    String policies(Fixture f) {
        return ",\"tagPrefix\":\"FV-1\",\"forceCriticality\":\"B\",\"defaultSeKind\":\""
                + f.kind()
                + "\"";
    }

    long logs(UUID id) {
        return authzJdbc.queryForObject(
                "select count(*) from sys.aud_log where action='asset.class.update' and doc_id=?",
                Long.class,
                id);
    }

    void unchanged(Fixture f) {
        assertThat(
                        authzJdbc.queryForObject(
                                "select version=0 and name='子类' and sort=0 and tag_prefix is null and force_criticality is null and default_se_kind is null from asset.equip_class where id=?",
                                Boolean.class,
                                f.leaf()))
                .isTrue();
        assertThat(logs(f.leaf())).isZero();
    }

    @Test
    void savesLocalPolicyWithoutInheritingOrChangingExistingReferences() throws Exception {
        var f = fixture(true);
        mockMvc.perform(get("/api/v1/asset/classes/{id}", f.leaf()).session(f.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tagPrefix").doesNotExist())
                .andExpect(jsonPath("$.forceCriticality").doesNotExist())
                .andExpect(jsonPath("$.defaultSeKind").doesNotExist());
        UUID maker = UUID.randomUUID(), model = UUID.randomUUID(), part = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.manufacturer(id,name) values(?,?)", maker, "历史厂商" + maker);
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id,common_attrs,remark,enabled,version) values(?,?,?,?,'{\"存量参数\":1}'::jsonb,'历史备注',false,4)",
                model,
                maker,
                model.toString(),
                f.leaf());
        authzJdbc.update(
                "insert into asset.class_part(id,class_id,code,name,enabled,version) values(?,?,'P','历史部位',false,3)",
                part,
                f.leaf());
        var rootBefore =
                authzJdbc.queryForMap("select * from asset.equip_class where id=?", f.root());
        var modelBefore = authzJdbc.queryForMap("select * from asset.model where id=?", model);
        var partBefore = authzJdbc.queryForMap("select * from asset.class_part where id=?", part);
        var leafBefore =
                authzJdbc.queryForMap("select * from asset.equip_class where id=?", f.leaf());
        update(f, f.leaf(), body(0, policies(f)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tagPrefix").value("FV-1"))
                .andExpect(jsonPath("$.forceCriticality").value("B"))
                .andExpect(jsonPath("$.defaultSeKind").value(f.kind()))
                .andExpect(jsonPath("$.version").value(1));
        var after = authzJdbc.queryForMap("select * from asset.equip_class where id=?", f.leaf());
        for (String field :
                new String[] {
                    "id",
                    "parent_id",
                    "path",
                    "level",
                    "code",
                    "domain_code",
                    "specialty_code",
                    "enabled"
                }) assertThat(after.get(field)).as(field).isEqualTo(leafBefore.get(field));
        assertThat(authzJdbc.queryForMap("select * from asset.equip_class where id=?", f.root()))
                .isEqualTo(rootBefore);
        assertThat(authzJdbc.queryForMap("select * from asset.model where id=?", model))
                .isEqualTo(modelBefore);
        assertThat(authzJdbc.queryForMap("select * from asset.class_part where id=?", part))
                .isEqualTo(partBefore);
        assertThat(logs(f.leaf())).isEqualTo(1);
        String detail =
                authzJdbc.queryForObject(
                        "select detail::text from sys.aud_log where action='asset.class.update' and doc_id=?",
                        String.class,
                        f.leaf());
        var event = objectMapper.readTree(detail);
        assertThat(
                        event.path("before").path("tagPrefix").isNull()
                                || event.path("before").path("tagPrefix").isMissingNode())
                .isTrue();
        assertThat(event.path("after").path("tagPrefix").asText()).isEqualTo("FV-1");
    }

    @Test
    void omissionPreservesAndNullClearsWithStoppedHistory() throws Exception {
        var f = fixture(true);
        update(f, f.leaf(), body(0, policies(f))).andExpect(status().isOk());
        authzJdbc.update(
                "update asset.equip_class set enabled=false where id in (?,?)", f.root(), f.leaf());
        authzJdbc.update("update asset.asset_domain set enabled=false where code=?", f.domain());
        authzJdbc.update(
                "update sys.cfg_dict_item set enabled=false where type_code='SE_CATALOG' and code=?",
                f.kind());
        update(f, f.leaf(), body(1, ""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tagPrefix").value("FV-1"))
                .andExpect(jsonPath("$.defaultSeKind").value(f.kind()))
                .andExpect(jsonPath("$.enabled").value(false));
        update(
                        f,
                        f.leaf(),
                        body(
                                2,
                                ",\"tagPrefix\":null,\"forceCriticality\":null,\"defaultSeKind\":null"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(3))
                .andExpect(jsonPath("$.tagPrefix").doesNotExist())
                .andExpect(jsonPath("$.forceCriticality").doesNotExist())
                .andExpect(jsonPath("$.defaultSeKind").doesNotExist())
                .andExpect(jsonPath("$.enabled").value(false));
        assertThat(
                        authzJdbc.queryForObject(
                                "select tag_prefix is null and force_criticality is null and default_se_kind is null and version=3 and not enabled from asset.equip_class where id=?",
                                Boolean.class,
                                f.leaf()))
                .isTrue();
        assertThat(logs(f.leaf())).isEqualTo(3);
    }

    @Test
    void rejectsNonLeafInvalidValuesAndStaleVersionsWithoutWrites() throws Exception {
        var f = fixture(true);
        for (UUID id : new UUID[] {f.root(), f.middle()}) {
            update(f, id, body(0, ",\"tagPrefix\":null")).andExpect(status().isConflict());
            assertThat(logs(id)).isZero();
        }
        for (String fields :
                new String[] {
                    ",\"tagPrefix\":\"\"",
                    ",\"tagPrefix\":\"lower\"",
                    ",\"tagPrefix\":\"ABCDEFGHI\"",
                    ",\"forceCriticality\":\"D\"",
                    ",\"forceCriticality\":\"a\"",
                    ",\"defaultSeKind\":\" \"",
                    ",\"defaultSeKind\":\"" + "X".repeat(33) + "\"",
                    ",\"policyProvided\":true",
                    ",\"level\":3"
                }) {
            update(f, f.leaf(), body(0, fields)).andExpect(status().isBadRequest());
            unchanged(f);
        }
        update(f, f.leaf(), body(1, policies(f))).andExpect(status().isConflict());
        unchanged(f);
        for (String kind : new String[] {"不存在", f.childKind(), f.stoppedKind()}) {
            update(f, f.leaf(), body(0, ",\"defaultSeKind\":\"" + kind + "\""))
                    .andExpect(status().isUnprocessableEntity());
            unchanged(f);
        }
        authzJdbc.update("update asset.equip_class set enabled=false where id=?", f.root());
        update(f, f.leaf(), body(0, policies(f))).andExpect(status().isConflict());
        unchanged(f);
        authzJdbc.update("update asset.equip_class set enabled=true where id=?", f.root());
        authzJdbc.update("update asset.asset_domain set enabled=false where code=?", f.domain());
        update(f, f.leaf(), body(0, policies(f))).andExpect(status().isUnprocessableEntity());
        unchanged(f);
    }

    @Test
    void readAndForeignScopeCannotWrite() throws Exception {
        var f = fixture(false);
        update(f, f.leaf(), body(0, policies(f))).andExpect(status().isNotFound());
        unchanged(f);
        var owned = fixture(true);
        authzJdbc.update(
                "update asset.equip_class set domain_code='OUTSIDE' where id=?", owned.leaf());
        update(owned, owned.leaf(), body(0, policies(owned))).andExpect(status().isNotFound());
        unchanged(owned);
    }

    // 只干预本次分类更新，其他请求和后台任务仍走真实审计。
    private AtomicInteger interceptLeafAudit(Fixture f, UnaryOperator<UUID> afterLog) {
        Thread request = Thread.currentThread();
        var calls = new AtomicInteger();
        doAnswer(
                        call -> {
                            assertThat(Thread.currentThread()).isSameAs(request);
                            assertThat(
                                            TransactionSynchronizationManager
                                                    .isActualTransactionActive())
                                    .isTrue();
                            assertThat(
                                            TransactionSynchronizationManager
                                                    .getCurrentTransactionName())
                                    .endsWith(".ClassificationMaintenanceService.update");
                            var source = Objects.requireNonNull(authzJdbc.getDataSource());
                            Object transaction =
                                    TransactionSynchronizationManager.getResource(source);
                            assertThat(transaction).isNotNull();
                            UUID receipt = (UUID) call.callRealMethod();
                            assertThat(receipt).isNotNull();
                            assertThat(TransactionSynchronizationManager.getResource(source))
                                    .isSameAs(transaction);
                            assertThat(
                                            authzJdbc.queryForObject(
                                                    "select version from asset.equip_class where id=?",
                                                    Long.class,
                                                    f.leaf()))
                                    .isEqualTo(1L);
                            assertThat(logs(f.leaf())).isEqualTo(1L);
                            assertThat(calls.incrementAndGet()).isEqualTo(1);
                            return afterLog.apply(receipt);
                        })
                .when(audit)
                .log(
                        argThat(
                                cmd ->
                                        cmd != null
                                                && "BUSINESS".equals(cmd.category())
                                                && "asset.class.update".equals(cmd.action())
                                                && "asset".equals(cmd.moduleCode())
                                                && "ASSET_CLASS".equals(cmd.docType())
                                                && f.leaf().equals(cmd.docId())));
        return calls;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void auditFailureOrEmptyReceiptRollsBack(boolean fail) throws Exception {
        var f = fixture(true);
        var calls =
                interceptLeafAudit(
                        f,
                        result -> {
                            if (fail) throw new IllegalStateException("受控审计失败");
                            return null;
                        });
        update(f, f.leaf(), body(0, policies(f))).andExpect(status().isInternalServerError());
        assertThat(calls.get()).isEqualTo(1);
        unchanged(f);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void controlledAuditRevocationOrIdentitySwitchRollsBack(boolean identity) throws Exception {
        var f = fixture(true);
        var calls =
                interceptLeafAudit(
                        f,
                        result -> {
                            if (identity) {
                                var p =
                                        new UserPrincipal(
                                                UUID.randomUUID(),
                                                null,
                                                null,
                                                "受控切换",
                                                false,
                                                List.of("asset:class:view", "asset:class:edit"));
                                SecurityContextHolder.getContext()
                                        .setAuthentication(
                                                new UsernamePasswordAuthenticationToken(
                                                        p, "", p.getAuthorities()));
                                assertThat(
                                                SecurityContextHolder.getContext()
                                                        .getAuthentication()
                                                        .getPrincipal())
                                        .isSameAs(p);
                            } else
                                assertThat(
                                                authzJdbc.update(
                                                        "delete from sys.auth_role_permission where role_id=? and permission_code='asset:class:edit'",
                                                        f.role()))
                                        .isEqualTo(1);
                            return result;
                        });
        update(f, f.leaf(), body(0, policies(f))).andExpect(status().isForbidden());
        assertThat(calls.get()).isEqualTo(1);
        unchanged(f);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.auth_role_permission where role_id=? and permission_code='asset:class:edit'",
                                Long.class,
                                f.role()))
                .isEqualTo(1);
    }

    @Test
    void dictionaryRevokedAfterActualAuditRollsBackNewReference() throws Exception {
        var f = fixture(true);
        var calls =
                interceptLeafAudit(
                        f,
                        result -> {
                            assertThat(
                                            authzJdbc.update(
                                                    "update sys.cfg_dict_item set enabled=false where type_code='SE_CATALOG' and code=?",
                                                    f.kind()))
                                    .isEqualTo(1);
                            return result;
                        });
        update(f, f.leaf(), body(0, policies(f))).andExpect(status().isUnprocessableEntity());
        assertThat(calls.get()).isEqualTo(1);
        unchanged(f);
        assertThat(
                        authzJdbc.queryForObject(
                                "select enabled from sys.cfg_dict_item where type_code='SE_CATALOG' and code=?",
                                Boolean.class,
                                f.kind()))
                .isTrue();
    }

    @Test
    void actualSchemaExposesNullablePoliciesAndNoInternalMarkers() throws Exception {
        var response =
                mockMvc.perform(get("/api/v1/openapi.json"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var schema =
                objectMapper
                        .readTree(response)
                        .path("components")
                        .path("schemas")
                        .path("ClassificationUpdateRequest");
        assertThat(schema.path("properties").size()).isEqualTo(6);
        assertThat(schema.path("required").size()).isEqualTo(3);
        assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
        for (String field : new String[] {"tagPrefix", "forceCriticality", "defaultSeKind"})
            assertThat(schema.path("properties").path(field).path("type").toString())
                    .contains("string", "null");
        assertThat(schema.path("properties").path("tagPrefix").path("maxLength").asInt())
                .isEqualTo(8);
        assertThat(schema.path("properties").path("defaultSeKind").path("maxLength").asInt())
                .isEqualTo(32);
    }
}
