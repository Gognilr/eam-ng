package com.plant.eam.attr.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.attr.api.*;
import com.plant.eam.attr.app.ClassTemplateDefaultsService;
import com.plant.eam.attr.spi.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayName("AC-ATTR-004 默认引用归属SPI协作，受控API；非真实对象授权")
class AC_ATTR_004_DefaultReferenceSpiTest {
    final UUID actor = UUID.randomUUID(),
            classId = UUID.randomUUID(),
            version = UUID.randomUUID(),
            template = UUID.randomUUID();
    final ObjectMapper mapper = new ObjectMapper();
    final ClassTemplateReferenceApi references = mock(ClassTemplateReferenceApi.class);
    final AttrTemplateApi templates = mock(AttrTemplateApi.class);
    final AttrClassReferenceGuard guard = mock(AttrClassReferenceGuard.class);
    final AttrDefaultReferenceValidator provider = mock(AttrDefaultReferenceValidator.class);
    ClassTemplateDefaultsService service;
    final ObjectNode values =
            mapper.createObjectNode().put("location", UUID.randomUUID().toString());

    void login(UUID id) {
        var p = new UserPrincipal(id, null, null, "受控身份", false, Set.of());
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(p, null, List.of()));
    }

    @BeforeEach
    void setup() {
        providers();
        login(actor);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        when(references.requireCurrent(classId, version))
                .thenReturn(
                        new TemplateVersionRef(
                                template,
                                version,
                                1,
                                "EQUIP_CLASS",
                                classId.toString(),
                                mapper.readTree(
                                        "{\"fields\":[{\"code\":\"location\",\"type\":\"REF_LOCATION\",\"name\":\"位置\"}]}")));
        when(templates.validate(eq(version), any(), eq(true)))
                .thenReturn(new ValidationResult(true, List.of()));
        when(provider.fieldType()).thenReturn("REF_LOCATION");
        when(provider.supports(any())).thenReturn(true);
        when(provider.requireAllowed(any())).thenAnswer(call -> call.getArgument(0));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        TransactionSynchronizationManager.clear();
    }

    void providers(AttrDefaultReferenceValidator... items) {
        service =
                new ClassTemplateDefaultsService(
                        references, templates, List.of(guard), List.of(items), mapper);
    }

    void denied() {
        assertThatThrownBy(() -> service.validate(classId, version, values))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("COMMON-403"));
    }

    @Test
    void controlledSingleProviderReceivesServerContext() {
        providers(provider);
        var result = service.validate(classId, version, values);
        assertThat(result.validation().valid()).isTrue();
        var captured = org.mockito.ArgumentCaptor.forClass(AttrDefaultReferenceContext.class);
        verify(provider).requireAllowed(captured.capture());
        var context = captured.getValue();
        assertThat(context.actorId()).isEqualTo(actor);
        assertThat(context.classId()).isEqualTo(classId);
        assertThat(context.templateVersionId()).isEqualTo(version);
        assertThat(context.values().get("location")).isEqualTo(values.get("location"));
        assertThat(result.values()).isEqualTo(values);
    }

    @Test
    void noProviderStillRejectsActualReferences() {
        var result = service.validate(classId, version, values);
        assertThat(result.validation().valid()).isFalse();
        assertThat(result.validation().errors())
                .anyMatch(e -> "REFERENCE_VALIDATION_UNAVAILABLE".equals(e.code()));
        assertThat(result.values()).isNull();
    }

    @Test
    void duplicateProviderRejectsBeforeAnyAuthorization() {
        providers(provider, provider);
        denied();
        verify(provider, never()).requireAllowed(any());
    }

    @Test
    void nullOrWrongIdentityReceiptFailsClosed() {
        providers(provider);
        when(provider.requireAllowed(any())).thenReturn(null);
        denied();
        when(provider.requireAllowed(any()))
                .thenAnswer(
                        call -> {
                            AttrDefaultReferenceContext c = call.getArgument(0);
                            return new AttrDefaultReferenceContext(
                                    UUID.randomUUID(),
                                    c.classId(),
                                    c.templateVersionId(),
                                    c.fieldType(),
                                    c.values());
                        });
        denied();
    }

    @Test
    void changedValuesOrTemplateReceiptFailsClosed() {
        providers(provider);
        when(provider.requireAllowed(any()))
                .thenAnswer(
                        call -> {
                            AttrDefaultReferenceContext c = call.getArgument(0);
                            return new AttrDefaultReferenceContext(
                                    c.actorId(),
                                    c.classId(),
                                    UUID.randomUUID(),
                                    c.fieldType(),
                                    c.values());
                        });
        denied();
        doAnswer(
                        call -> {
                            AttrDefaultReferenceContext c = call.getArgument(0);
                            return new AttrDefaultReferenceContext(
                                    c.actorId(),
                                    c.classId(),
                                    c.templateVersionId(),
                                    c.fieldType(),
                                    Map.of());
                        })
                .when(provider)
                .requireAllowed(any());
        denied();
    }

    @Test
    void identitySwitchOrFinalClassRevocationRejectsSuccessReceipt() {
        providers(provider);
        when(provider.requireAllowed(any()))
                .thenAnswer(
                        call -> {
                            login(UUID.randomUUID());
                            return call.getArgument(0);
                        });
        denied();
        login(actor);
        when(provider.requireAllowed(any()))
                .thenAnswer(
                        call -> {
                            doThrow(
                                            new BizException(
                                                    com.plant.eam.common.CommonErrors
                                                            .ACCESS_DENIED))
                                    .when(guard)
                                    .lockWritableTarget(classId);
                            return call.getArgument(0);
                        });
        denied();
    }

    @Test
    void contextCannotBeMutatedThroughSourceOrAccessor() {
        var value = mapper.createObjectNode().put("nested", 1);
        var context =
                new AttrDefaultReferenceContext(
                        actor, classId, version, "FILE", Map.of("files", value));
        value.put("nested", 2);
        ((ObjectNode) context.values().get("files")).put("nested", 3);
        assertThat(context.values().get("files").path("nested").asInt()).isEqualTo(1);
        assertThatThrownBy(() -> context.values().put("extra", values))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
