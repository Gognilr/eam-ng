package com.plant.eam.attr.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.attr.api.*;
import com.plant.eam.attr.app.ClassTemplateDefaultsService;
import com.plant.eam.attr.spi.AttrClassReferenceGuard;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

@DisplayName("AC-ATTR-004 型号部分默认值校验回调/提供方边界，受控API；非真实并发")
class AC_ATTR_004_ClassTemplateDefaultsBoundaryTest {
    final UUID actor = UUID.randomUUID(),
            classId = UUID.randomUUID(),
            version = UUID.randomUUID(),
            template = UUID.randomUUID();
    final ObjectMapper mapper = new ObjectMapper();
    final AttrTemplateApi templates = mock(AttrTemplateApi.class);
    final ClassTemplateReferenceApi references = mock(ClassTemplateReferenceApi.class);
    final AttrClassReferenceGuard guard = mock(AttrClassReferenceGuard.class);
    final ClassTemplateDefaultsService service =
            new ClassTemplateDefaultsService(
                    references, templates, List.of(guard), List.of(), mapper);
    final TemplateVersionRef ref =
            new TemplateVersionRef(
                    template,
                    version,
                    1,
                    "EQUIP_CLASS",
                    classId.toString(),
                    mapper.readTree(
                            "{\"fields\":[{\"code\":\"power\",\"name\":\"功率\",\"type\":\"NUMBER\"}]}"));

    void login(UUID id) {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(
                                new UserPrincipal(id, null, null, "测试", false, Set.of()),
                                null,
                                List.of()));
    }

    @BeforeEach
    void setup() {
        login(actor);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        when(references.requireCurrent(classId, version)).thenReturn(ref);
        when(templates.validate(eq(version), any(), eq(true)))
                .thenReturn(new ValidationResult(true, List.of()));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        TransactionSynchronizationManager.clear();
    }

    void denied(Runnable r, String code) {
        assertThatThrownBy(r::run)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    @Test
    void missingIdentityAndTransactionOrGuardFailClosed() {
        SecurityContextHolder.clearContext();
        denied(() -> service.validate(classId, null, null), "COMMON-401");
        login(actor);
        TransactionSynchronizationManager.setActualTransactionActive(false);
        denied(() -> service.validate(classId, null, null), "COMMON-403");
        TransactionSynchronizationManager.setActualTransactionActive(true);
        denied(
                () ->
                        new ClassTemplateDefaultsService(
                                        references, templates, List.of(), List.of(), mapper)
                                .validate(classId, null, null),
                "COMMON-403");
        denied(
                () ->
                        new ClassTemplateDefaultsService(
                                        references,
                                        templates,
                                        List.of(guard, guard),
                                        List.of(),
                                        mapper)
                                .validate(classId, null, null),
                "COMMON-403");
        verifyNoInteractions(references, templates);
    }

    @Test
    void identitySwitchInsideValueValidationRejectsResult() {
        when(templates.validate(eq(version), any(), eq(true)))
                .thenAnswer(
                        call -> {
                            login(UUID.randomUUID());
                            return new ValidationResult(true, List.of());
                        });
        denied(
                () -> service.validate(classId, version, mapper.readTree("{\"power\":1}")),
                "COMMON-403");
    }

    @Test
    void finalReferenceRevocationRejectsEvenValidValues() {
        when(references.requireCurrent(classId, version))
                .thenReturn(ref)
                .thenThrow(new BizException(com.plant.eam.common.CommonErrors.NOT_FOUND));
        denied(
                () -> service.validate(classId, version, mapper.readTree("{\"power\":1}")),
                "COMMON-404");
    }

    @Test
    void missingOrWrongReferenceProviderFailsClosed() {
        when(references.requireCurrent(classId, version)).thenReturn(null);
        denied(() -> service.validate(classId, version, mapper.createObjectNode()), "COMMON-403");
        when(references.requireCurrent(classId, version))
                .thenReturn(
                        new TemplateVersionRef(
                                template,
                                UUID.randomUUID(),
                                1,
                                "EQUIP_CLASS",
                                classId.toString(),
                                ref.definition()));
        denied(() -> service.validate(classId, version, mapper.createObjectNode()), "COMMON-403");
        verifyNoInteractions(templates);
    }

    @Test
    void nullOrContradictoryValidationProviderFailsClosed() {
        when(templates.validate(eq(version), any(), eq(true))).thenReturn(null);
        denied(() -> service.validate(classId, version, mapper.createObjectNode()), "COMMON-403");
        when(templates.validate(eq(version), any(), eq(true)))
                .thenReturn(new ValidationResult(false, List.of()));
        denied(() -> service.validate(classId, version, mapper.createObjectNode()), "COMMON-403");
    }

    @Test
    void finalGuardRevocationAlsoProtectsNoTemplateEmptyValues() {
        doNothing()
                .doThrow(new BizException(com.plant.eam.common.CommonErrors.NOT_FOUND))
                .when(guard)
                .lockWritableTarget(classId);
        denied(() -> service.validate(classId, null, null), "COMMON-404");
        verifyNoInteractions(references, templates);
    }

    @Test
    void validationProviderCannotMutateAcceptedValues() {
        when(templates.validate(eq(version), any(), eq(true)))
                .thenAnswer(
                        call -> {
                            ((tools.jackson.databind.node.ObjectNode) call.getArgument(1))
                                    .put("power", 99);
                            return new ValidationResult(true, List.of());
                        });
        var result = service.validate(classId, version, mapper.readTree("{\"power\":1}"));
        assertThat(result.validation().valid()).isTrue();
        assertThat(result.values().get("power").asInt()).isEqualTo(1);
    }

    @Test
    void publishedDefinitionChangeDuringValidationIsRejected() {
        var changed =
                new TemplateVersionRef(
                        template,
                        version,
                        1,
                        "EQUIP_CLASS",
                        classId.toString(),
                        mapper.readTree("{\"fields\":[]}"));
        when(references.requireCurrent(classId, version)).thenReturn(ref, changed);
        denied(
                () -> service.validate(classId, version, mapper.readTree("{\"power\":1}")),
                "ATTR-005");
    }
}
