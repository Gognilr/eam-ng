package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.app.EquipmentReferenceSourceService;
import com.plant.eam.attr.api.HistoricalReferenceValuesApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-003 旧版本类型/真实设备来源；非引用目标或保存验收")
class AC_ASSET_003_ReferenceSourceTest extends AuthzScenarioSupport {
    @Autowired HistoricalReferenceValuesApi history;
    @Autowired EquipmentReferenceSourceService sources;
    @Autowired PlatformTransactionManager transactions;
    UUID equipment, version, row, actor;
    static final java.util.concurrent.atomic.AtomicInteger sequence =
            new java.util.concurrent.atomic.AtomicInteger(6000000);

    JsonNode values() {
        return objectMapper.readTree(
                "{\"target\":\"00000000-0000-0000-0000-000000000099\",\"memo\":\"旧文本\"}");
    }

    void fixture() throws Exception {
        var users = createDemoUsers();
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:edit')",
                authorRoleId(users));
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'WRITE',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                authorRoleId(users));
        equipment = UUID.randomUUID();
        version = UUID.randomUUID();
        row = UUID.randomUUID();
        UUID classification = UUID.randomUUID(), template = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'历史引用分类','D-A','S-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,?,'历史引用模板','EQUIP_CLASS',?,false)",
                template,
                template.toString(),
                classification.toString());
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'RETIRED',cast(? as jsonb))",
                version,
                template,
                "{\"fields\":[{\"code\":\"target\",\"type\":\"REF_EQUIPMENT\"},{\"code\":\"memo\",\"type\":\"TEXT\"}],\"subtables\":[{\"code\":\"ROWS\",\"fields\":[{\"code\":\"target\",\"type\":\"REF_LOCATION\"}]}],\"recordTypes\":[{\"code\":\"OLD\",\"fields\":[{\"code\":\"target\",\"type\":\"REF_PERSON\"}]}]}");
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,attrs,attr_version_id) values(?,?,'原引用设备',?,'S-A','D-A','SCRAPPED',cast(? as jsonb),?)",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet()),
                classification,
                values().toString(),
                version);
        authzJdbc.update(
                "insert into asset.equipment_sub_row(id,equipment_id,subtable_code,row_no,data,attr_version_id) values(?,?,'ROWS',1,cast(? as jsonb),?)",
                row,
                equipment,
                values().toString(),
                version);
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        actor =
                ((com.plant.eam.common.security.UserPrincipal)
                                SecurityContextHolder.getContext()
                                        .getAuthentication()
                                        .getPrincipal())
                        .userId();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("AC-ASSET-003 停用/RETIRED原版本按原分区解释，JSON返回不能改内部值")
    void historicalPartitionsKeepTheirOriginalTypes() throws Exception {
        fixture();
        var root = history.describe(version, "FIELD", null, values());
        assertThat(root.values()).containsKey("REF_EQUIPMENT");
        assertThat(root.values().get("REF_EQUIPMENT")).containsOnlyKeys("target");
        assertThat(root.values().get("REF_EQUIPMENT").get("target"))
                .isEqualTo(values().get("target"));
        assertThat(history.describe(version, "SUBTABLE", "ROWS", values()).values())
                .containsOnlyKeys("REF_LOCATION");
        assertThat(history.describe(version, "RECORD", "OLD", values()).values())
                .containsOnlyKeys("REF_PERSON");
        assertThat(history.describe(version, "SUBTABLE", "ABSENT", values()).values()).isEmpty();
        assertThatThrownBy(() -> root.values().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("AC-ASSET-003 首次真实根值缓存，写后新值不得再捕获冒充旧值，JSON不可改")
    void firstServerSnapshotCannotBeReplacedByNewlyWrittenValues() throws Exception {
        fixture();
        var initial = sources.field(equipment, 0);
        var changed = values();
        ((ObjectNode) changed).put("target", UUID.randomUUID().toString());
        authzJdbc.update(
                "update asset.equipment set attrs=cast(? as jsonb),version=1 where id=?",
                changed.toString(),
                equipment);
        var again = sources.field(equipment, 1);
        assertThat(again.previousValues()).isEqualTo(values());
        assertThat(again.references().values().get("REF_EQUIPMENT").get("target"))
                .isEqualTo(values().get("target"));
        ((ObjectNode) initial.previousValues()).put("target", "不能改内部原值");
        assertThat(again.previousValues()).isEqualTo(values());
    }

    @Test
    @DisplayName("AC-ASSET-003 子行原类型来自原分区，跨子表挂接拒绝")
    void subRowSourceIsBoundToCurrentParentAndPartition() throws Exception {
        fixture();
        assertThat(sources.subRow(equipment, 0, "ROWS", row).references().values())
                .containsOnlyKeys("REF_LOCATION");
        assertThat(sources.subRow(equipment, 0, "ROWS", null).references().values()).isEmpty();
        assertThatThrownBy(() -> sources.subRow(equipment, 0, "OTHER", row))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
    }

    @Test
    @DisplayName("AC-ASSET-003 父版本/范围重新核验，缓存不能放行")
    void parentVersionAndCurrentScopeCannotBeBypassedByCache() throws Exception {
        fixture();
        sources.field(equipment, 0);
        assertThatThrownBy(() -> sources.field(equipment, 2))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(409));
        authzJdbc.update("update asset.equipment set domain_code='D-B' where id=?", equipment);
        assertThatThrownBy(() -> sources.field(equipment, 0))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
    }

    @ParameterizedTest
    @ValueSource(strings = {"DEFINITION", "KIND"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("AC-ASSET-003 历史定义或模板归属提交前变更真实回滚")
    void lateHistoricalDefinitionChangeCannotCommit(String change) throws Exception {
        fixture();
        String original =
                authzJdbc.queryForObject(
                        "select definition::text from sys.attr_template_version where id=?",
                        String.class,
                        version);
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .executeWithoutResult(
                                                tx -> {
                                                    history.describe(
                                                            version, "FIELD", null, values());
                                                    if ("DEFINITION".equals(change))
                                                        authzJdbc.update(
                                                                "update sys.attr_template_version set definition=jsonb_set(definition,'{fields,0,type}','\"REF_PERSON\"'::jsonb) where id=?",
                                                                version);
                                                    else
                                                        authzJdbc.update(
                                                                "update sys.attr_template set target_kind='DOC_EXT' where id=(select template_id from sys.attr_template_version where id=?)",
                                                                version);
                                                }))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(409));
        assertThat(
                        authzJdbc.queryForObject(
                                "select definition::text from sys.attr_template_version where id=?",
                                String.class,
                                version))
                .isEqualTo(original);
        assertThat(
                        authzJdbc.queryForObject(
                                "select t.target_kind from sys.attr_template t join sys.attr_template_version v on v.template_id=t.id where v.id=?",
                                String.class,
                                version))
                .isEqualTo("EQUIP_CLASS");
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("AC-ASSET-003 REQUIRES_NEW来源独立，外层恢复且完成后缓存清理")
    void suspendedAndCompletedTransactionsCannotShareOldValues() throws Exception {
        fixture();
        UUID other = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,attrs,attr_version_id) select ?,'EQ0000002',name,class_id,specialty_code,domain_code,use_status,attrs,attr_version_id from asset.equipment where id=?",
                other,
                equipment);
        var inner = new TransactionTemplate(transactions);
        inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        String replacement = UUID.randomUUID().toString();
        new TransactionTemplate(transactions)
                .executeWithoutResult(
                        tx -> {
                            assertThat(sources.field(equipment, 0).previousValues())
                                    .isEqualTo(values());
                            inner.executeWithoutResult(
                                    it -> {
                                        sources.field(other, 0);
                                        authzJdbc.update(
                                                "update asset.equipment set attrs=jsonb_set(attrs,'{target}',to_jsonb(cast(? as text))),version=1 where id=?",
                                                replacement,
                                                other);
                                    });
                            assertThat(sources.field(equipment, 0).previousValues())
                                    .isEqualTo(values());
                            assertThat(
                                            sources.field(other, 1)
                                                    .previousValues()
                                                    .path("target")
                                                    .asString())
                                    .isEqualTo(replacement);
                        });
        String afterCompletion = UUID.randomUUID().toString();
        authzJdbc.update(
                "update asset.equipment set attrs=jsonb_set(attrs,'{target}',to_jsonb(cast(? as text))),version=2 where id=?",
                afterCompletion,
                other);
        new TransactionTemplate(transactions)
                .executeWithoutResult(
                        tx ->
                                assertThat(
                                                sources.field(other, 2)
                                                        .previousValues()
                                                        .path("target")
                                                        .asString())
                                        .isEqualTo(afterCompletion));
    }

    @Test
    void missingVersionOrIdentityFailsClosed() throws Exception {
        fixture();
        assertThatThrownBy(() -> history.describe(UUID.randomUUID(), "FIELD", null, values()))
                .isInstanceOf(BizException.class);
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> history.describe(version, "FIELD", null, values()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(401));
    }
}
