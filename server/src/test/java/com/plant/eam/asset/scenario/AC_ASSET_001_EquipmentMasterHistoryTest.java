package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.app.EquipmentMasterChangeService;
import com.plant.eam.asset.support.EquipmentReviewSupport;
import com.plant.eam.audit.api.ChangeHistoryApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-001 Q-539设备字段历史，真实IAM/嵌入PG；非普通PUT验收")
class AC_ASSET_001_EquipmentMasterHistoryTest extends EquipmentReviewSupport {
    private org.springframework.mock.web.MockHttpSession applicant;
    @Autowired ChangeHistoryApi changes;
    @Autowired EquipmentMasterChangeService master;
    @Autowired PlatformTransactionManager transactions;
    UUID equipment, role;
    static final AtomicInteger sequence = new AtomicInteger(9200000);

    void fixture() throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        for (String permission : List.of("asset:equipment:view", "asset:equipment:edit"))
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    permission);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'WRITE',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role);
        UUID classification = UUID.randomUUID();
        equipment = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'历史测试分类','D-A','S-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,tech_status,attrs) values(?,?,'原设备',?,'S-A','D-A','RUNNING','GOOD','{}'::jsonb)",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet()),
                classification);
        var session = login(users.authorUsername(), users.authorPassword());
        applicant = session;
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("AC-ASSET-001 EQUIPMENT字段历史通过既有设备view和READ可读，保留原值")
    void readsTrackedHistoryThroughEquipmentScope() throws Exception {
        fixture();
        UUID log = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.aud_change_log(id,entity_type,entity_id,diff,source,changed_at) values(?,'EQUIPMENT',?,'[{\"field\":\"name\",\"old\":\"旧名称\",\"new\":\"原设备\"}]'::jsonb,'WEB','2026-10-01T00:00:00Z')",
                log,
                equipment);
        assertThat(changes.history("EQUIPMENT", equipment))
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.id()).isEqualTo(log);
                            assertThat(row.diff().get(0).get("old").asText()).isEqualTo("旧名称");
                        });
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("AC-ASSET-001 真实事务保存多字段/成对参数版本/父版本和审计，原系统字段及历史保留")
    void recordsActualChangesInOneCommittedTransaction() throws Exception {
        fixture();
        UUID template = UUID.randomUUID(),
                oldVersion = UUID.randomUUID(),
                newVersion = UUID.randomUUID();
        UUID classification =
                authzJdbc.queryForObject(
                        "select class_id from asset.equipment where id=?", UUID.class, equipment);
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,?,'历史版本夹具','EQUIP_CLASS',?,true)",
                template,
                template.toString(),
                classification.toString());
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'RETIRED','{\"fields\":[]}'::jsonb),(?,?,2,'PUBLISHED','{\"fields\":[]}'::jsonb)",
                oldVersion,
                template,
                newVersion,
                template);
        authzJdbc.update(
                "update asset.equipment set attr_version_id=? where id=?", oldVersion, equipment);
        UUID actor =
                ((UserPrincipal)
                                SecurityContextHolder.getContext()
                                        .getAuthentication()
                                        .getPrincipal())
                        .userId();
        authzJdbc.update(
                "update sys.attr_template_version set definition=?::jsonb where id=?",
                "{\"fields\":[{\"code\":\"power\",\"name\":\"功率\",\"type\":\"NUMBER\"}],\"recordTypes\":[],\"subtables\":[]}",
                newVersion);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?",
                newVersion,
                template);
        var snapshot =
                objectMapper
                        .createObjectNode()
                        .put("version", 0)
                        .put("name", "新设备")
                        .put("remark", "维护备注")
                        .put("attrVersionId", newVersion.toString());
        snapshot.putObject("attrs").put("power", 12);
        var originalIdentity = SecurityContextHolder.getContext();
        confirmReview(submitMaster(applicant, equipment, snapshot.toString()));
        SecurityContextHolder.setContext(originalIdentity);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(
                status -> {
                    ObjectNode desired = (ObjectNode) master.fields(equipment, 0);
                    desired.put("name", "新设备");
                    desired.put("remark", "维护备注");
                    ((ObjectNode) desired.get("parameters").get("attrs")).put("power", 12);
                    ((ObjectNode) desired.get("parameters"))
                            .put("attr_version_id", newVersion.toString());
                    assertThat(
                                    master.update(
                                            equipment,
                                            0,
                                            desired,
                                            () ->
                                                    authzJdbc.update(
                                                            "update asset.equipment set name='新设备',remark='维护备注',attrs='{\"power\":12}'::jsonb,attr_version_id=? where id=?",
                                                            newVersion,
                                                            equipment)))
                            .isEqualTo(1);
                    // 调用者修改原输入不能影响已冻结的历史和提交回执。
                    desired.put("name", "调用后修改输入");
                });
        var first = changes.history("EQUIPMENT", equipment);
        assertThat(first)
                .singleElement()
                .satisfies(
                        log -> {
                            assertThat(log.changedBy()).isEqualTo(actor);
                            assertThat(log.source()).isEqualTo("WEB");
                            assertThat(log.diff()).hasSize(4);
                            var fields = new HashMap<String, JsonNode>();
                            log.diff()
                                    .forEach(diff -> fields.put(diff.path("field").asText(), diff));
                            assertThat(fields.get("name").path("old").asText()).isEqualTo("原设备");
                            assertThat(fields.get("name").path("new").asText()).isEqualTo("新设备");
                            assertThat(fields.get("parameters").path("old").path("attrs"))
                                    .isEmpty();
                            assertThat(
                                            fields.get("parameters")
                                                    .path("new")
                                                    .path("attrs")
                                                    .path("power")
                                                    .asInt())
                                    .isEqualTo(12);
                            assertThat(
                                            fields.get("parameters")
                                                    .path("new")
                                                    .get("attr_version_id")
                                                    .asText())
                                    .isEqualTo(newVersion.toString());
                            assertThat(
                                            fields.get("parameters")
                                                    .path("old")
                                                    .path("attr_version_id")
                                                    .asText())
                                    .isEqualTo(oldVersion.toString());
                            assertThat(fields.get("version").path("old").asInt()).isZero();
                            assertThat(fields.get("version").path("new").asInt()).isEqualTo(1);
                        });
        tx.executeWithoutResult(
                status -> {
                    ObjectNode desired = (ObjectNode) master.fields(equipment, 1);
                    desired.putNull("remark");
                    master.update(
                            equipment,
                            1,
                            desired,
                            () ->
                                    authzJdbc.update(
                                            "update asset.equipment set remark=null where id=?",
                                            equipment));
                });
        assertThat(changes.history("EQUIPMENT", equipment))
                .hasSize(2)
                .anySatisfy(log -> assertThat(log.id()).isEqualTo(first.getFirst().id()));
        assertThat(
                        authzJdbc.queryForObject(
                                "select use_status from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo("RUNNING");
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(2);
        assertThat(auditCount()).isEqualTo(2);
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.attr_template_version where id=?",
                                String.class,
                                oldVersion))
                .isEqualTo("RETIRED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"WRONG_EXPECTED", "SYSTEM", "NEW_SCOPE", "THROW"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("AC-ASSET-001 写后不符/系统字段/新范围/回调失败均回滚父/字段历史/审计")
    void invalidWritesRollBack(String kind) throws Exception {
        fixture();
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .executeWithoutResult(
                                                status -> {
                                                    ObjectNode desired =
                                                            (ObjectNode)
                                                                    master.fields(equipment, 0);
                                                    desired.put("name", "预期名称");
                                                    if ("NEW_SCOPE".equals(kind))
                                                        desired.put("domain_code", "D-B");
                                                    master.update(
                                                            equipment,
                                                            0,
                                                            desired,
                                                            () -> {
                                                                authzJdbc.update(
                                                                        "update asset.equipment set name=? where id=?",
                                                                        "WRONG_EXPECTED"
                                                                                        .equals(
                                                                                                kind)
                                                                                ? "其他名称"
                                                                                : "预期名称",
                                                                        equipment);
                                                                if ("SYSTEM".equals(kind))
                                                                    authzJdbc.update(
                                                                            "update asset.equipment set use_status='STANDBY' where id=?",
                                                                            equipment);
                                                                if ("NEW_SCOPE".equals(kind))
                                                                    authzJdbc.update(
                                                                            "update asset.equipment set domain_code='D-B' where id=?",
                                                                            equipment);
                                                                if ("THROW".equals(kind))
                                                                    throw new IllegalStateException(
                                                                            "受控写失败");
                                                            });
                                                }))
                .isInstanceOf(
                        "THROW".equals(kind) ? IllegalStateException.class : BizException.class);
        originalAndNoLogs();
    }

    @ParameterizedTest
    @ValueSource(strings = {"DATA", "PERMISSION", "IDENTITY"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("AC-ASSET-001 真实外层事务返回后改父/撤edit/清身份，提交前拒绝并回滚")
    void lateChangesRollBack(String kind) throws Exception {
        fixture();
        var context = SecurityContextHolder.getContext();
        try {
            assertThatThrownBy(
                            () ->
                                    new TransactionTemplate(transactions)
                                            .executeWithoutResult(
                                                    status -> {
                                                        ObjectNode desired =
                                                                (ObjectNode)
                                                                        master.fields(equipment, 0);
                                                        desired.put("name", "预期名称");
                                                        master.update(
                                                                equipment,
                                                                0,
                                                                desired,
                                                                () ->
                                                                        authzJdbc.update(
                                                                                "update asset.equipment set name='预期名称' where id=?",
                                                                                equipment));
                                                        if ("DATA".equals(kind))
                                                            authzJdbc.update(
                                                                    "update asset.equipment set remark='返回后改动' where id=?",
                                                                    equipment);
                                                        if ("PERMISSION".equals(kind))
                                                            authzJdbc.update(
                                                                    "delete from sys.auth_role_permission where role_id=? and permission_code='asset:equipment:edit'",
                                                                    role);
                                                        if ("IDENTITY".equals(kind))
                                                            SecurityContextHolder.clearContext();
                                                    }))
                    .isInstanceOf(BizException.class);
        } finally {
            SecurityContextHolder.setContext(context);
        }
        originalAndNoLogs();
    }

    @Test
    @DisplayName("AC-ASSET-001 历史读取范围外/不存在404，缺身份拒绝；不泄漏字段历史")
    void historyReadFailsClosed() throws Exception {
        fixture();
        authzJdbc.update("update asset.equipment set domain_code='D-B' where id=?", equipment);
        assertThatThrownBy(() -> changes.history("EQUIPMENT", equipment))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
        assertThatThrownBy(() -> changes.history("EQUIPMENT", UUID.randomUUID()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> changes.history("EQUIPMENT", equipment))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(401));
    }

    @Test
    @DisplayName("AC-ASSET-001 事务外及过期版本不能执行历史写入")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void requiresActualTransactionAndCurrentVersion() throws Exception {
        fixture();
        assertThatThrownBy(() -> master.fields(equipment, 0))
                .isInstanceOf(
                        org.springframework.transaction.IllegalTransactionStateException.class);
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .executeWithoutResult(
                                                status -> master.fields(equipment, 1)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(409));
        originalAndNoLogs();
    }

    long auditCount() {
        return authzJdbc.queryForObject(
                "select count(*) from sys.aud_log where doc_id=? and category='BUSINESS'",
                Long.class,
                equipment);
    }

    void originalAndNoLogs() {
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select name from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo("原设备");
        assertThat(
                        authzJdbc.queryForObject(
                                "select use_status from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo("RUNNING");
        assertThat(changes.history("EQUIPMENT", equipment)).isEmpty();
        assertThat(auditCount()).isZero();
    }
}
