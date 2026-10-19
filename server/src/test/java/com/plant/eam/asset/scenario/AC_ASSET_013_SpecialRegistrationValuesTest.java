package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.attr.api.*;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.support.DemoIntegrationTest;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ArrayNode;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-013 Q-569真实模板值校验及PG共享锁；非登记保存/引用授权验收")
class AC_ASSET_013_SpecialRegistrationValuesTest extends AuthzScenarioSupport {
    @Autowired SpecialRegistrationValuesApi values;
    @Autowired PlatformTransactionManager manager;
    final String kind = UUID.randomUUID().toString().replace("-", "");
    static final String DEFINITION =
            "{\"fields\":[{\"code\":\"value\",\"name\":\"参数\",\"type\":\"NUMBER\",\"required\":true,\"min\":0,\"max\":10},{\"code\":\"related\",\"name\":\"关联设备\",\"type\":\"REF_EQUIPMENT\"},{\"code\":\"files\",\"name\":\"文件\",\"type\":\"FILE\"}]}";

    void identify() throws Exception {
        var users = createDemoUsers();
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    UUID template(String target, boolean enabled, String status) {
        UUID id = UUID.randomUUID(), version = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,?,'登记完整值测试','SE_REG',?,?)",
                id,
                id.toString(),
                target,
                enabled);
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,?,?::jsonb)",
                version,
                id,
                status,
                DEFINITION);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", version, id);
        return version;
    }

    void rejected(Runnable action, String code) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    @Test
    @DisplayName("AC-ASSET-013 当前发布登记字段按完整值核必填/范围，规范化不补默认")
    void validatesCompleteValues() throws Exception {
        identify();
        UUID version = template(kind, true, "PUBLISHED");
        var valid =
                values.validate(
                        kind, version, objectMapper.readTree("{\"value\":5,\"unknown\":\"不保留\"}"));
        assertThat(valid).isNotNull();
        assertThat(valid.validation().valid()).isTrue();
        assertThat(valid.values().path("value").intValue()).isEqualTo(5);
        assertThat(valid.values().has("unknown")).isFalse();
        var missing = values.validate(kind, version, objectMapper.createObjectNode());
        assertThat(missing.validation().valid()).isFalse();
        assertThat(missing.values()).isNull();
        assertThat(missing.validation().errors())
                .extracting(FieldValidationError::code)
                .contains("REQUIRED");
        assertThat(missing.referenceValues()).isEmpty();
        assertThat(
                        values.validate(kind, version, objectMapper.readTree("{\"value\":11}"))
                                .validation()
                                .valid())
                .isFalse();
    }

    @Test
    @DisplayName("AC-ASSET-013 原可用精确优先/通用回退保留，旧版和跨种类模板拒绝")
    void selectsCurrentTemplateOnly() throws Exception {
        identify();
        UUID general = template(null, true, "PUBLISHED");
        assertThat(values.requireFields(kind, general).versionId()).isEqualTo(general);
        UUID exact = template(kind, false, "PUBLISHED");
        assertThat(values.requireFields(kind, general).versionId()).isEqualTo(general);
        authzJdbc.update(
                "update sys.attr_template set enabled=true where current_version_id=?", exact);
        rejected(() -> values.requireFields(kind, general), "ATTR-005");
        assertThat(values.requireFields(kind, exact).targetRef()).isEqualTo(kind);
        rejected(() -> values.requireFields("OTHER-KIND", exact), "ATTR-005");
    }

    @Test
    @DisplayName("AC-ASSET-013 草稿/退役版本不能用于登记完整值")
    void rejectsUnpublishedVersions() throws Exception {
        identify();
        UUID version = template(kind, true, "DRAFT");
        rejected(() -> values.requireFields(kind, version), "ATTR-005");
        authzJdbc.update(
                "update sys.attr_template_version set status='RETIRED' where id=?", version);
        rejected(() -> values.requireFields(kind, version), "ATTR-005");
    }

    @Test
    @DisplayName("AC-ASSET-013 REF/FILE清单和值深复制，不作为真实对象授权")
    void keepsReferenceShapeImmutable() throws Exception {
        identify();
        UUID version = template(kind, true, "PUBLISHED"),
                related = UUID.randomUUID(),
                file = UUID.randomUUID();
        var input =
                objectMapper.readTree(
                        "{\"value\":5,\"related\":\""
                                + related
                                + "\",\"files\":[\""
                                + file
                                + "\"]}");
        var result = values.validate(kind, version, input);
        assertThat(result.validation().valid()).isTrue();
        assertThat(result.referenceValues().keySet()).containsExactly("FILE", "REF_EQUIPMENT");
        assertThat(result.referenceValues().get("REF_EQUIPMENT").get("related").asString())
                .isEqualTo(related.toString());
        ((ArrayNode) result.referenceValues().get("FILE").get("files")).removeAll();
        assertThat(result.referenceValues().get("FILE").get("files")).hasSize(1);
        assertThatThrownBy(() -> result.referenceValues().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("AC-ASSET-013 无可信主体/只读事务拒绝，不能直接借校验API绕过上下文")
    void rejectsInvalidExecutionContext() throws Exception {
        UUID version = template(kind, true, "PUBLISHED");
        rejected(() -> values.requireFields(kind, version), "COMMON-401");
        identify();
        var readOnly = new TransactionTemplate(manager);
        readOnly.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        readOnly.setReadOnly(true);
        rejected(() -> readOnly.execute(s -> values.requireFields(kind, version)), "COMMON-403");
    }

    @Test
    @DisplayName("AC-ASSET-013 已提交夹具上PG两连接验证模板/版本共享锁；非完整业务并发")
    void holdsTemplateAndVersionSharedLocks() throws Exception {
        identify();
        var committed = new TransactionTemplate(manager);
        committed.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        UUID version = committed.execute(s -> template(kind, true, "PUBLISHED"));
        var selected = values.requireFields(kind, version);
        assertBlocked(
                "update sys.attr_template set enabled=false where id=?", selected.templateId());
        assertBlocked(
                "update sys.attr_template_version set change_note='共享锁竞争测试' where id=?", version);
    }

    @Test
    @DisplayName("AC-ASSET-013 旧登记用退役SE_REG原字段类型，不被当前模板类型覆盖，回执深复制")
    void describesRetiredHistoricalTypes() throws Exception {
        identify();
        UUID old = template(kind, true, "RETIRED");
        UUID template =
                authzJdbc.queryForObject(
                        "select template_id from sys.attr_template_version where id=?",
                        UUID.class,
                        old);
        UUID current = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,2,'PUBLISHED',?::jsonb)",
                current,
                template,
                "{\"fields\":[{\"code\":\"related\",\"name\":\"新类型\",\"type\":\"REF_PERSON\"}]}");
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", current, template);
        UUID related = UUID.randomUUID(), file = UUID.randomUUID();
        var input =
                objectMapper.readTree(
                        "{\"related\":\"" + related + "\",\"files\":[\"" + file + "\"]}");
        var history = values.describeHistorical(old, input);
        assertThat(history).isNotNull();
        assertThat(history.versionId()).isEqualTo(old);
        assertThat(history.scope()).isEqualTo("FIELD");
        assertThat(history.scopeCode()).isNull();
        assertThat(history.values().keySet()).containsExactly("FILE", "REF_EQUIPMENT");
        assertThat(history.values().get("REF_EQUIPMENT").get("related").asString())
                .isEqualTo(related.toString());
        ((ArrayNode) history.values().get("FILE").get("files")).removeAll();
        assertThat(history.values().get("FILE").get("files")).hasSize(1);
        assertThatThrownBy(() -> history.values().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("AC-ASSET-013 历史解析拒绝数组旧值及非SE_REG版本，不扩张旧Class接口")
    void rejectsInvalidHistoricalSource() throws Exception {
        identify();
        UUID version = template(kind, true, "PUBLISHED");
        rejected(
                () -> values.describeHistorical(version, objectMapper.createArrayNode()),
                "COMMON-400");
        authzJdbc.update(
                "update sys.attr_template set target_kind='EQUIP_CLASS' where current_version_id=?",
                version);
        rejected(
                () -> values.describeHistorical(version, objectMapper.createObjectNode()),
                "ATTR-005");
    }

    @Test
    @Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    @DisplayName("AC-ASSET-013 历史定义返回后受控晚变在真实提交前拒绝并回滚；非真实业务并发")
    void rejectsHistoricalDefinitionLateMutation() throws Exception {
        identify();
        UUID version = template(kind, true, "RETIRED");
        var transaction = new TransactionTemplate(manager);
        rejected(
                () ->
                        transaction.execute(
                                s -> {
                                    assertThat(
                                                    values.describeHistorical(
                                                            version,
                                                            objectMapper.createObjectNode()))
                                            .isNotNull();
                                    authzJdbc.update(
                                            "update sys.attr_template_version set definition=?::jsonb where id=?",
                                            "{\"fields\":[]}",
                                            version);
                                    return null;
                                }),
                "ATTR-005");
        assertThat(
                        authzJdbc.queryForObject(
                                "select definition::text from sys.attr_template_version where id=?",
                                String.class,
                                version))
                .isEqualTo(
                        authzJdbc.queryForObject(
                                "select ?::jsonb::text", String.class, DEFINITION));
    }

    void assertBlocked(String sql, UUID id) throws Exception {
        try (Connection connection = authzJdbc.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            try (Statement settings = connection.createStatement()) {
                settings.execute("set local lock_timeout='100ms'");
            }
            try (PreparedStatement update = connection.prepareStatement(sql)) {
                update.setObject(1, id);
                assertThatThrownBy(update::executeUpdate)
                        .isInstanceOfSatisfying(
                                SQLException.class,
                                e -> assertThat(e.getSQLState()).isEqualTo("55P03"));
            } finally {
                connection.rollback();
            }
        }
    }
}
