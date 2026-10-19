package com.plant.eam.attr.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.attr.api.*;
import com.plant.eam.attr.app.ClassTemplateReferenceService;
import com.plant.eam.attr.spi.AttrClassReferenceGuard;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import java.sql.ResultSet;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

@DisplayName("AC-ATTR-004 模板引用提供方/身份/事务返回边界，受控API/JDBC；非真实并发")
class AC_ATTR_004_ClassTemplateReferenceBoundaryTest {
    final UUID user = UUID.randomUUID(),
            classId = UUID.randomUUID(),
            templateId = UUID.randomUUID(),
            versionId = UUID.randomUUID();
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final AttrTemplateApi templates = mock(AttrTemplateApi.class);
    final AttrClassReferenceGuard guard = mock(AttrClassReferenceGuard.class);
    final ObjectMapper mapper = new ObjectMapper();
    final ClassTemplateReferenceService service =
            new ClassTemplateReferenceService(jdbc, templates, mapper, List.of(guard));
    final TemplateVersionRef candidate =
            new TemplateVersionRef(
                    templateId,
                    versionId,
                    1,
                    "EQUIP_CLASS",
                    classId.toString(),
                    mapper.readTree("{\"fields\":[]}"));
    final ResultSet rs = mock(ResultSet.class);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() throws Exception {
        login(user);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        when(templates.templateFor("EQUIP_CLASS", classId.toString()))
                .thenReturn(Optional.of(candidate));
        when(rs.getObject("template_id", UUID.class)).thenReturn(templateId);
        when(rs.getObject("current_version_id", UUID.class)).thenReturn(versionId);
        when(rs.getString("target_kind")).thenReturn("EQUIP_CLASS");
        when(rs.getString("target_ref")).thenReturn(classId.toString());
        when(rs.getBoolean("enabled")).thenReturn(true);
        when(rs.getInt("version_no")).thenReturn(1);
        when(rs.getString("status")).thenReturn("PUBLISHED");
        when(rs.getString("definition")).thenReturn("{\"fields\":[]}");
        when(jdbc.query(anyString(), any(RowMapper.class), eq(templateId), eq(versionId)))
                .thenAnswer(
                        call -> {
                            RowMapper<?> rowMapper = call.getArgument(1);
                            return List.of(rowMapper.mapRow(rs, 0));
                        });
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    void login(UUID user) {
        var p = new UserPrincipal(user, null, null, "受控用户", false, List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(p, "", p.getAuthorities()));
    }

    void rejected(ClassTemplateReferenceService target, String code) {
        assertThatThrownBy(() -> target.requireCurrent(classId, versionId))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    @Test
    void absentIdentityHasNoProviderCalls() {
        SecurityContextHolder.clearContext();
        rejected(service, "COMMON-401");
        verifyNoInteractions(guard, templates, jdbc);
    }

    @Test
    void absentOrDuplicateGuardHasNoProviderCalls() {
        rejected(
                new ClassTemplateReferenceService(jdbc, templates, mapper, List.of()),
                "COMMON-403");
        rejected(
                new ClassTemplateReferenceService(jdbc, templates, mapper, List.of(guard, guard)),
                "COMMON-403");
        verifyNoInteractions(guard, templates, jdbc);
    }

    @Test
    void missingCallerTransactionIsDenied() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
        rejected(service, "COMMON-403");
        verifyNoInteractions(guard, templates, jdbc);
    }

    @Test
    void guardIdentitySwitchBeforeResolveIsDenied() {
        doAnswer(
                        call -> {
                            login(UUID.randomUUID());
                            return null;
                        })
                .when(guard)
                .lockWritableTarget(classId);
        rejected(service, "COMMON-403");
        verifyNoInteractions(templates, jdbc);
    }

    @Test
    void nullOrWrongTemplateProviderHasNoSql() {
        when(templates.templateFor("EQUIP_CLASS", classId.toString())).thenReturn(null);
        rejected(service, "COMMON-403");
        when(templates.templateFor("EQUIP_CLASS", classId.toString()))
                .thenReturn(
                        Optional.of(
                                new TemplateVersionRef(
                                        templateId,
                                        versionId,
                                        1,
                                        "EQUIP_CLASS",
                                        UUID.randomUUID().toString(),
                                        candidate.definition())));
        rejected(service, "COMMON-403");
        verifyNoInteractions(jdbc);
    }

    @Test
    @SuppressWarnings("unchecked")
    void sqlReturnSwitchingIdentityIsDenied() {
        when(jdbc.query(anyString(), any(RowMapper.class), eq(templateId), eq(versionId)))
                .thenAnswer(
                        call -> {
                            RowMapper<?> rowMapper = call.getArgument(1);
                            var row = rowMapper.mapRow(rs, 0);
                            login(UUID.randomUUID());
                            return List.of(row);
                        });
        rejected(service, "COMMON-403");
    }

    @Test
    void guardRevocationAfterLockDoesNotReturnDefinition() {
        var calls = new AtomicInteger();
        doAnswer(
                        call -> {
                            if (calls.incrementAndGet() == 2)
                                throw new BizException(CommonErrors.NOT_FOUND);
                            return null;
                        })
                .when(guard)
                .lockWritableTarget(classId);
        rejected(service, "COMMON-404");
        verify(guard, times(2)).lockWritableTarget(classId);
    }

    @Test
    void selectionChangeAfterLockIsDenied() {
        when(templates.templateFor("EQUIP_CLASS", classId.toString()))
                .thenReturn(
                        Optional.of(candidate),
                        Optional.of(
                                new TemplateVersionRef(
                                        templateId,
                                        UUID.randomUUID(),
                                        2,
                                        "EQUIP_CLASS",
                                        classId.toString(),
                                        candidate.definition())));
        rejected(service, "ATTR-005");
    }

    @Test
    void lockedVersionMustStillBePublished() throws Exception {
        when(rs.getString("status")).thenReturn("DRAFT");
        rejected(service, "ATTR-005");
    }
}
