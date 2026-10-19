package com.plant.eam.attr.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;

import com.plant.eam.attr.api.*;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ATTR-005 当前发布模板分区完整值校验；真实IAM/嵌入PG，非设备保存或引用授权验收")
class AC_ATTR_005_ClassScopedValuesTest extends AuthzScenarioSupport {
    @Autowired ClassScopedValuesApi values;

    @MockitoSpyBean(name = "attrTemplateService")
    AttrTemplateApi templates;

    UUID classId = UUID.randomUUID();
    static final String DEFINITION =
            """
        {"fields":[{"code":"value","name":"参数","type":"NUMBER","required":true,"min":0,"max":10}],
         "subtables":[{"code":"CELLS","name":"电池行","fields":[{"code":"value","name":"容量","type":"NUMBER","required":true,"min":0,"max":10}]}],
         "recordTypes":[{"code":"CHANGE","name":"更换记录","fields":[{"code":"value","name":"电压","type":"NUMBER","required":true,"min":0,"max":10},{"code":"related","name":"关联设备","type":"REF_EQUIPMENT"},{"code":"files","name":"文件","type":"FILE"}]}]}
        """;

    void identify() throws Exception {
        var user = createDemoUsers();
        var session = login(user.authorUsername(), user.authorPassword());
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
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,?,'分区测试模板','EQUIP_CLASS',?,?)",
                id,
                id.toString(),
                target,
                enabled);
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,?,cast(? as jsonb))",
                version,
                id,
                status,
                DEFINITION);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", version, id);
        return version;
    }

    @ParameterizedTest
    @CsvSource({"FIELD,", "SUBTABLE,CELLS", "RECORD,CHANGE"})
    void locksCurrentScopeAndRequiresCompleteValues(String scope, String code) throws Exception {
        identify();
        UUID version = template(classId.toString(), true, "PUBLISHED");
        var result =
                values.validate(
                        classId,
                        version,
                        scope,
                        code,
                        objectMapper.readTree("{\"value\":5,\"unknown\":\"不保留\"}"));
        assertThat(result).isNotNull();
        assertThat(result.templateVersionId()).isEqualTo(version);
        assertThat(result.validation().valid()).isTrue();
        assertThat(result.values().path("value").intValue()).isEqualTo(5);
        assertThat(result.values().has("unknown")).isFalse();
        var missing =
                values.validate(classId, version, scope, code, objectMapper.createObjectNode());
        assertThat(missing.validation().valid()).isFalse();
        assertThat(missing.validation().errors())
                .extracting(FieldValidationError::code)
                .contains("REQUIRED");
        assertThat(missing.values()).isNull();
        assertThat(missing.referenceValues()).isEmpty();
        var invalid =
                values.validate(
                        classId, version, scope, code, objectMapper.readTree("{\"value\":11}"));
        assertThat(invalid.validation().valid()).isFalse();
        assertThat(invalid.values()).isNull();
    }

    void rejected(Runnable work, String code) {
        assertThatThrownBy(work::run)
                .isInstanceOfSatisfying(
                        BizException.class, error -> assertThat(error.code()).isEqualTo(code));
    }

    @Test
    void followsExistingAvailableExactAndGeneralFallback() throws Exception {
        identify();
        UUID general = template(null, true, "PUBLISHED");
        var data = objectMapper.readTree("{\"value\":5}");
        assertThat(values.validate(classId, general, "FIELD", null, data).validation().valid())
                .isTrue();
        UUID exact = template(classId.toString(), false, "PUBLISHED");
        assertThat(values.validate(classId, general, "FIELD", null, data).validation().valid())
                .isTrue();
        authzJdbc.update(
                "update sys.attr_template set enabled=true where current_version_id=?", exact);
        rejected(() -> values.validate(classId, general, "FIELD", null, data), "ATTR-005");
        assertThat(values.validate(classId, exact, "FIELD", null, data).templateVersionId())
                .isEqualTo(exact);
    }

    @ParameterizedTest
    @ValueSource(strings = {"DRAFT", "RETIRED"})
    void unpublishedVersionCannotBeUsed(String status) throws Exception {
        identify();
        UUID version = template(classId.toString(), true, status);
        rejected(
                () ->
                        values.validate(
                                classId, version, "FIELD", null, objectMapper.createObjectNode()),
                "ATTR-005");
    }

    @Test
    void malformedScopeAndStaleVersionAreRejected() throws Exception {
        identify();
        UUID version = template(classId.toString(), true, "PUBLISHED");
        var input = objectMapper.readTree("{\"value\":5}");
        rejected(
                () -> values.validate(classId, UUID.randomUUID(), "FIELD", null, input),
                "ATTR-005");
        rejected(() -> values.validate(classId, version, "OTHER", null, input), "COMMON-400");
        rejected(() -> values.validate(classId, version, "RECORD", null, input), "COMMON-400");
        rejected(() -> values.validate(classId, version, "FIELD", "CHANGE", input), "COMMON-400");
        rejected(() -> values.validate(classId, version, "RECORD", "UNKNOWN", input), "ATTR-004");
    }

    @Test
    void referencesAreImmutableShapeReceiptsWithoutObjectAuthorization() throws Exception {
        identify();
        UUID version = template(classId.toString(), true, "PUBLISHED"),
                related = UUID.randomUUID(),
                file = UUID.randomUUID();
        var input =
                objectMapper.readTree(
                        "{\"value\":5,\"related\":\""
                                + related
                                + "\",\"files\":[\""
                                + file
                                + "\"]}");
        var result = values.validate(classId, version, "RECORD", "CHANGE", input);
        assertThat(result.validation().valid()).isTrue();
        assertThat(result.referenceValues().keySet()).containsExactly("FILE", "REF_EQUIPMENT");
        assertThat(result.referenceValues().get("REF_EQUIPMENT").get("related").asString())
                .isEqualTo(related.toString());
        ((tools.jackson.databind.node.ObjectNode) input).put("value", 99);
        ((tools.jackson.databind.node.ObjectNode) result.values()).put("value", 100);
        ((tools.jackson.databind.node.ArrayNode) result.referenceValues().get("FILE").get("files"))
                .removeAll();
        assertThat(result.values().path("value").intValue()).isEqualTo(5);
        assertThat(result.referenceValues().get("FILE").get("files")).hasSize(1);
        assertThatThrownBy(() -> result.referenceValues().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void absentTrustedIdentityCannotResolveTemplate() {
        SecurityContextHolder.clearContext();
        rejected(
                () ->
                        values.validate(
                                classId,
                                UUID.randomUUID(),
                                "FIELD",
                                null,
                                objectMapper.createObjectNode()),
                "COMMON-401");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACTOR", "VERSION"})
    void callbackIdentityOrCurrentVersionChangeCannotReturnValues(String change) throws Exception {
        identify();
        UUID version = template(classId.toString(), true, "PUBLISHED");
        AttrTemplateApi target =
                org.springframework.test.util.AopTestUtils.getUltimateTargetObject(templates);
        doAnswer(
                        call -> {
                            Object result = call.callRealMethod();
                            if ("ACTOR".equals(change)) {
                                var other =
                                        new UserPrincipal(
                                                UUID.randomUUID(),
                                                null,
                                                null,
                                                "受控切换主体",
                                                false,
                                                List.of());
                                SecurityContextHolder.getContext()
                                        .setAuthentication(
                                                new UsernamePasswordAuthenticationToken(
                                                        other, "", other.getAuthorities()));
                            } else
                                authzJdbc.update(
                                        "update sys.attr_template_version set status='RETIRED' where id=?",
                                        version);
                            return result;
                        })
                .when(target)
                .normalizeScope(eq(version), eq("FIELD"), isNull(), any());
        rejected(
                () ->
                        values.validate(
                                classId,
                                version,
                                "FIELD",
                                null,
                                objectMapper.readTree("{\"value\":5}")),
                "ACTOR".equals(change) ? "COMMON-403" : "ATTR-005");
    }
}
