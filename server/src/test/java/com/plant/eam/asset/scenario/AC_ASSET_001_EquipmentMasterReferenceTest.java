package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.asset.app.EquipmentMasterChangeService;
import com.plant.eam.asset.app.EquipmentMasterReferenceService;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ObjectNode;

@DemoIntegrationTest
@DisplayName("AC-ASSET-001 Q-536设备专用主数据引用，真实IAM/嵌入PG，无POST/PUT完成声明")
class AC_ASSET_001_EquipmentMasterReferenceTest extends AuthzScenarioSupport {
    @Autowired EquipmentMasterReferenceService references;
    @Autowired EquipmentMasterChangeService master;
    @Autowired PlatformTransactionManager transactions;
    UUID equipment, root, middle, leaf, manufacturer, model, role, classRule;
    MockHttpSession session;
    String domain, specialty;
    static final AtomicInteger sequence = new AtomicInteger(9300000);

    void fixture() throws Exception {
        fixture(false);
    }

    void fixture(boolean scopeAdministration) throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        domain = "D" + UUID.randomUUID().toString().substring(0, 8);
        specialty = "S" + UUID.randomUUID().toString().substring(0, 8);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:edit')",
                role);
        if (scopeAdministration)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'sys:role:edit')",
                    role);
        for (String type : List.of("EQUIPMENT", "ASSET_CLASS")) {
            UUID rule = UUID.randomUUID();
            if ("ASSET_CLASS".equals(type)) classRule = rule;
            authzJdbc.update(
                    "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,cast(? as varchar(40)[]),'ALL','SPECIFIED',cast(? as varchar(32)[]),'SPECIFIED',cast(? as varchar(32)[]),0)",
                    rule,
                    role,
                    "EQUIPMENT".equals(type) ? "WRITE" : "READ",
                    "{" + type + "}",
                    "{" + specialty + "}",
                    "{" + domain + "}");
        }
        authzJdbc.update(
                "insert into asset.asset_domain(code,name,enabled) values(?,'引用测试域',true)", domain);
        authzJdbc.update(
                "insert into sys.cfg_dict_item(type_code,code,name,enabled) values('SPECIALTY',?,'引用测试专业',true)",
                specialty);
        root = UUID.randomUUID();
        middle = UUID.randomUUID();
        leaf = UUID.randomUUID();
        UUID parent = null;
        String path = "/";
        int level = 0;
        for (UUID id : List.of(root, middle, leaf)) {
            path += id + "/";
            authzJdbc.update(
                    "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,?,?,'引用分类',?,?)",
                    id,
                    parent,
                    path,
                    ++level,
                    id.toString(),
                    domain,
                    specialty);
            parent = id;
        }
        manufacturer = UUID.randomUUID();
        model = UUID.randomUUID();
        equipment = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.manufacturer(id,name,enabled) values(?,?,true)",
                manufacturer,
                manufacturer.toString());
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id,common_attrs) values(?,?,?,?,'{\"defaultPower\":12}'::jsonb)",
                model,
                manufacturer,
                model.toString(),
                leaf);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'引用父设备',?,?,?,'RUNNING')",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet()),
                leaf,
                specialty,
                domain);
        session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("AC-ASSET-001 仅equipment:edit与设备WRITE/叶类READ即可选择，不借目录权限")
    void equipmentEditorCanSelectWithClassRead() throws Exception {
        fixture();
        new TransactionTemplate(transactions)
                .executeWithoutResult(
                        tx -> {
                            var selected =
                                    references.lockForEdit(equipment, 0, leaf, manufacturer, model);
                            assertThat(selected.classification().id()).isEqualTo(leaf);
                            assertThat(selected.classification().domainCode()).isEqualTo(domain);
                            assertThat(selected.model().manufacturerId()).isEqualTo(manufacturer);
                            assertThat(selected.model().availableActions()).isEmpty();
                            assertThat(selected.model().commonAttrs().path("defaultPower").asInt())
                                    .isEqualTo(12);
                        });
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ANCESTOR", "LEAF", "MAKER", "MODEL", "DOMAIN", "SPECIALTY"})
    @DisplayName("AC-ASSET-001 分类/祖先/制造商/型号/域专业停用拒绝新引用且无业务写入")
    void disabledReferencesAreRejected(String kind) throws Exception {
        fixture();
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .executeWithoutResult(
                                                tx -> {
                                                    switch (kind) {
                                                        case "ANCESTOR" ->
                                                                authzJdbc.update(
                                                                        "update asset.equip_class set enabled=false where id=?",
                                                                        middle);
                                                        case "LEAF" ->
                                                                authzJdbc.update(
                                                                        "update asset.equip_class set enabled=false where id=?",
                                                                        leaf);
                                                        case "MAKER" ->
                                                                authzJdbc.update(
                                                                        "update asset.manufacturer set enabled=false where id=?",
                                                                        manufacturer);
                                                        case "MODEL" ->
                                                                authzJdbc.update(
                                                                        "update asset.model set enabled=false where id=?",
                                                                        model);
                                                        case "DOMAIN" ->
                                                                authzJdbc.update(
                                                                        "update asset.asset_domain set enabled=false where code=?",
                                                                        domain);
                                                        case "SPECIALTY" ->
                                                                authzJdbc.update(
                                                                        "update sys.cfg_dict_item set enabled=false where type_code='SPECIALTY' and code=?",
                                                                        specialty);
                                                        default -> throw new AssertionError(kind);
                                                    }
                                                    references.lockForEdit(
                                                            equipment,
                                                            0,
                                                            leaf,
                                                            manufacturer,
                                                            model);
                                                }))
                .isInstanceOf(BizException.class);
        unchanged();
    }

    @ParameterizedTest
    @ValueSource(strings = {"NO_CLASS_READ", "EQUIPMENT_READ_ONLY", "MISMATCH"})
    @DisplayName("AC-ASSET-001 分类无READ/设备只有READ返回404，真实三项混搭422")
    void rejectsScopeAndMismatches(String kind) throws Exception {
        fixture();
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .executeWithoutResult(
                                                tx -> {
                                                    UUID submittedMaker = manufacturer;
                                                    if ("NO_CLASS_READ".equals(kind))
                                                        authzJdbc.update(
                                                                "update sys.auth_scope_rule set domain_codes=ARRAY['OTHER']::varchar(32)[] where id=?",
                                                                classRule);
                                                    if ("EQUIPMENT_READ_ONLY".equals(kind))
                                                        authzJdbc.update(
                                                                "update sys.auth_scope_rule set access='READ' where role_id=? and access='WRITE'",
                                                                role);
                                                    if ("MISMATCH".equals(kind)) {
                                                        submittedMaker = UUID.randomUUID();
                                                        authzJdbc.update(
                                                                "insert into asset.manufacturer(id,name) values(?,?)",
                                                                submittedMaker,
                                                                submittedMaker.toString());
                                                    }
                                                    references.lockForEdit(
                                                            equipment,
                                                            0,
                                                            leaf,
                                                            submittedMaker,
                                                            model);
                                                }))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e ->
                                assertThat(e.status().value())
                                        .isEqualTo("MISMATCH".equals(kind) ? 422 : 404));
        unchanged();
    }

    @Test
    @DisplayName("AC-ASSET-001 新分类READ不代替拟保存设备WRITE")
    void proposedEquipmentScopeMustAlsoBeWritable() throws Exception {
        fixture();
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .executeWithoutResult(
                                                tx -> {
                                                    authzJdbc.update(
                                                            "update sys.auth_scope_rule set domain_scope='ALL',domain_codes=ARRAY[]::varchar(32)[] where id=?",
                                                            classRule);
                                                    for (UUID id : List.of(root, middle, leaf))
                                                        authzJdbc.update(
                                                                "update asset.equip_class set domain_code='OTHER' where id=?",
                                                                id);
                                                    references.lockForEdit(
                                                            equipment,
                                                            0,
                                                            leaf,
                                                            manufacturer,
                                                            model);
                                                }))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
        unchanged();
    }

    @Test
    @DisplayName("AC-ASSET-001 同事务真实字段追踪推进父版本后，引用回执仍允许合法提交")
    void allowsLegitimateParentVersionAdvance() throws Exception {
        fixture();
        new TransactionTemplate(transactions)
                .executeWithoutResult(
                        tx -> {
                            references.lockForEdit(equipment, 0, leaf, manufacturer, model);
                            ObjectNode fields = (ObjectNode) master.fields(equipment, 0);
                            fields.put("remark", "普通维护");
                            master.update(
                                    equipment,
                                    0,
                                    fields,
                                    () ->
                                            authzJdbc.update(
                                                    "update asset.equipment set remark='普通维护' where id=?",
                                                    equipment));
                        });
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_change_log where entity_type='EQUIPMENT' and entity_id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CLASS", "MODEL", "DOMAIN", "SCOPE", "IDENTITY"})
    @DisplayName("AC-ASSET-001 返回后改目标/停域/真实撤分类范围/清身份，提交前整批回滚")
    void lateChangesCannotCommit(String kind) throws Exception {
        fixture("SCOPE".equals(kind));
        var originalContext = SecurityContextHolder.getContext();
        try {
            assertThatThrownBy(
                            () ->
                                    new TransactionTemplate(transactions)
                                            .executeWithoutResult(
                                                    tx -> {
                                                        references.lockForEdit(
                                                                equipment,
                                                                0,
                                                                leaf,
                                                                manufacturer,
                                                                model);
                                                        if ("CLASS".equals(kind))
                                                            authzJdbc.update(
                                                                    "update asset.equip_class set name='晚变' where id=?",
                                                                    leaf);
                                                        if ("MODEL".equals(kind))
                                                            authzJdbc.update(
                                                                    "update asset.model set remark='晚变' where id=?",
                                                                    model);
                                                        if ("DOMAIN".equals(kind))
                                                            authzJdbc.update(
                                                                    "update asset.asset_domain set enabled=false where code=?",
                                                                    domain);
                                                        if ("IDENTITY".equals(kind))
                                                            SecurityContextHolder.clearContext();
                                                        if ("SCOPE".equals(kind)) {
                                                            var context =
                                                                    SecurityContextHolder
                                                                            .getContext();
                                                            try {
                                                                mockMvc.perform(
                                                                                delete(
                                                                                                "/api/v1/authz/roles/{id}/scope-rules/{ruleId}",
                                                                                                role,
                                                                                                classRule)
                                                                                        .param(
                                                                                                "version",
                                                                                                "0")
                                                                                        .session(
                                                                                                session)
                                                                                        .with(
                                                                                                csrf()))
                                                                        .andExpect(
                                                                                status().isNoContent());
                                                            } catch (Exception failure) {
                                                                throw new AssertionError(
                                                                        "真实范围撤销入口失败", failure);
                                                            } finally {
                                                                SecurityContextHolder.setContext(
                                                                        context);
                                                            }
                                                        }
                                                        // 与真正字段追踪同事务推进父版本；晚变必须连同父/历史/审计回滚。
                                                        if (!"IDENTITY".equals(kind)
                                                                && !"SCOPE".equals(kind)) {
                                                            ObjectNode fields =
                                                                    (ObjectNode)
                                                                            master.fields(
                                                                                    equipment, 0);
                                                            fields.put("remark", "应回滚");
                                                            master.update(
                                                                    equipment,
                                                                    0,
                                                                    fields,
                                                                    () ->
                                                                            authzJdbc.update(
                                                                                    "update asset.equipment set remark='应回滚' where id=?",
                                                                                    equipment));
                                                        }
                                                    }))
                    .isInstanceOf(BizException.class);
        } finally {
            SecurityContextHolder.setContext(originalContext);
        }
        unchanged();
        assertThat(
                        authzJdbc.queryForObject(
                                "select name from asset.equip_class where id=?",
                                String.class,
                                leaf))
                .isEqualTo("引用分类");
        assertThat(
                        authzJdbc.queryForObject(
                                "select enabled from asset.asset_domain where code=?",
                                Boolean.class,
                                domain))
                .isTrue();
    }

    void unchanged() {
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_change_log where entity_type='EQUIPMENT' and entity_id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and category='BUSINESS'",
                                Integer.class,
                                equipment))
                .isZero();
    }
}
