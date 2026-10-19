package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.app.SpecialRegistrationEligibilityGuard;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@DemoIntegrationTest
@DisplayName("AC-ASSET-013 Q-568真实IAM/WRITE/事务资格；非登记PUT或动态参数授权")
class AC_ASSET_013_SpecialRegistrationEligibilityTest extends AuthzScenarioSupport {
    @Autowired SpecialRegistrationEligibilityGuard guard;
    @Autowired PlatformTransactionManager manager;
    @Autowired ObjectMapper mapper;
    static final AtomicInteger codes = new AtomicInteger(7300000);

    @AfterEach
    void clearIdentity() {
        SecurityContextHolder.clearContext();
    }

    void loginForWrite(boolean edit) throws Exception {
        var users = createDemoUsers();
        authorize(users, edit);
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
    }

    UUID special(String domain) {
        UUID id = equipment(domain);
        authzJdbc.update(
                "update asset.equipment set special_equipment=true,se_kind_code=? where id=?",
                id.toString().replace("-", ""),
                id);
        return id;
    }

    Optional<com.plant.eam.attr.api.TemplateVersionRef> check(
            UUID id, Integer version, UUID template, JsonNode attrs) {
        return new TransactionTemplate(manager)
                .execute(s -> guard.require(id, version, template, attrs));
    }

    void rejects(Runnable action, String code) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    void authorize(DemoUsers users, boolean allowed) {
        UUID role = authorRoleId(users);
        if (allowed)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:edit')",
                    role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'WRITE',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role);
    }

    UUID equipment(String domain) {
        UUID classification = UUID.randomUUID(), equipment = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code) values(?,?,1,?,'登记读取分类','S-A',?)",
                classification,
                "/" + classification + "/",
                classification.toString(),
                domain);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'登记读取设备',?,'S-A',?,'SCRAPPED')",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", codes.incrementAndGet()),
                classification,
                domain);
        return equipment;
    }

    @Test
    @DisplayName("AC-ASSET-013 当前标记false首次登记拒绝409，无父/登记写入")
    void rejectsUnmarkedCreation() throws Exception {
        loginForWrite(true);
        UUID id = equipment("D-A");
        var before = authzJdbc.queryForMap("select * from asset.equipment where id=?", id);
        rejects(() -> check(id, 0, null, null), "ASSET-027");
        assertThat(authzJdbc.queryForMap("select * from asset.equipment where id=?", id))
                .isEqualTo(before);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.special_equipment_reg where equipment_id=?",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    @DisplayName("AC-ASSET-013 标记false也拒绝既存登记修改，原记录完整保留")
    void rejectsUnmarkedExistingRegistration() throws Exception {
        loginForWrite(true);
        UUID id = equipment("D-A");
        authzJdbc.update(
                "insert into asset.special_equipment_reg(equipment_id,reg_cert_no) values(?,'SAVED-CERT')",
                id);
        var before =
                authzJdbc.queryForMap(
                        "select * from asset.special_equipment_reg where equipment_id=?", id);
        rejects(() -> check(id, 0, null, null), "ASSET-027");
        assertThat(
                        authzJdbc.queryForMap(
                                "select * from asset.special_equipment_reg where equipment_id=?",
                                id))
                .isEqualTo(before);
    }

    @Test
    @DisplayName("AC-ASSET-013 无绑定可进入固定字段资格分支，空动态值不造模板或登记")
    void permitsEmptyValuesWithoutBinding() throws Exception {
        loginForWrite(true);
        UUID id = special("D-A");
        assertThat(check(id, 0, null, null)).isEmpty();
        assertThat(check(id, 0, null, mapper.createObjectNode())).isEmpty();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.special_equipment_reg where equipment_id=?",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    @DisplayName("AC-ASSET-013 无绑定时非空动态值/数组拒绝422，旧版本拒绝409")
    void rejectsDynamicValuesWithoutBinding() throws Exception {
        loginForWrite(true);
        UUID id = special("D-A");
        rejects(
                () -> check(id, 0, null, mapper.createObjectNode().put("extra", "value")),
                "COMMON-422");
        rejects(() -> check(id, 0, null, mapper.createArrayNode()), "COMMON-422");
        rejects(() -> check(id, 0, UUID.randomUUID(), null), "COMMON-409-VERSION");
    }

    @Test
    @DisplayName("AC-ASSET-013 通用绑定未发布不得冒充无模板，拒绝409")
    void rejectsUnavailableGenericBinding() throws Exception {
        loginForWrite(true);
        UUID id = special("D-A");
        new TransactionTemplate(manager)
                .executeWithoutResult(
                        s -> {
                            authzJdbc.update(
                                    "insert into sys.attr_template(code,name,target_kind) values(?,'登记守卫通用测试','SE_REG')",
                                    UUID.randomUUID().toString());
                            rejects(() -> guard.require(id, 0, null, null), "ASSET-028");
                            s.setRollbackOnly();
                        });
    }

    @Test
    @DisplayName("AC-ASSET-013 可用发布版返回原元数据，旧请求版409；不是动态值已获授权")
    void selectsPublishedTemplateAndRejectsOldVersion() throws Exception {
        loginForWrite(true);
        UUID id = special("D-A");
        String kind = id.toString().replace("-", "");
        UUID template =
                authzJdbc.queryForObject(
                        "insert into sys.attr_template(code,name,target_kind,target_ref) values(?,'发布登记守卫测试','SE_REG',?) returning id",
                        UUID.class,
                        UUID.randomUUID().toString(),
                        kind);
        UUID version =
                authzJdbc.queryForObject(
                        "insert into sys.attr_template_version(template_id,version_no,status,definition) values(?,1,'PUBLISHED',?::jsonb) returning id",
                        UUID.class,
                        template,
                        "{\"fields\":[]}");
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", version, template);
        var selected = check(id, 0, version, mapper.createObjectNode()).orElseThrow();
        assertThat(selected.templateId()).isEqualTo(template);
        assertThat(selected.versionId()).isEqualTo(version);
        assertThat(selected.targetRef()).isEqualTo(kind);
        rejects(() -> check(id, 0, UUID.randomUUID(), null), "COMMON-409-VERSION");
    }

    @Test
    @DisplayName("AC-ASSET-013 范围外优先404，不能通过特种标记错误探测设备")
    void rejectsInvisibleBeforeFlag() throws Exception {
        loginForWrite(true);
        UUID id = equipment("D-B");
        rejects(() -> check(id, 0, null, null), "COMMON-404");
    }

    @Test
    @DisplayName("AC-ASSET-013 缺edit优先403，不暴露特种标记或登记是否存在")
    void rejectsPermissionBeforeFlag() throws Exception {
        loginForWrite(false);
        UUID id = equipment("D-A");
        rejects(() -> check(id, 0, null, null), "COMMON-403");
    }
}
