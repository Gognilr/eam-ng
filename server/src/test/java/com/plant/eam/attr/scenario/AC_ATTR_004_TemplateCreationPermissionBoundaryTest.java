package com.plant.eam.attr.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.plant.eam.attr.app.AttrTemplateCreationService;
import com.plant.eam.attr.app.AttrTemplateService;
import com.plant.eam.attr.spi.AttrClassBindingGuard;
import com.plant.eam.attr.spi.AttrTemplatePermissionGuard;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@DisplayName("AC-ATTR-004 新精确模板创建权限提供方失败关闭，受控SPI")
class AC_ATTR_004_TemplateCreationPermissionBoundaryTest {
    private final UUID actor = UUID.randomUUID();
    private final AttrTemplateService templates = mock(AttrTemplateService.class);
    private final AttrClassBindingGuard classGuard = mock(AttrClassBindingGuard.class);
    private final AttrTemplatePermissionGuard permissionGuard =
            mock(AttrTemplatePermissionGuard.class);

    @BeforeEach
    void setup() {
        login(actor);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void missingProviderDeniedBeforeTargetAccess() {
        denied(List.of());
    }

    @Test
    void duplicateProvidersDeniedBeforeTargetAccess() {
        denied(List.of(permissionGuard, mock(AttrTemplatePermissionGuard.class)));
        verifyNoInteractions(permissionGuard);
    }

    @Test
    void nullReceiptDeniedBeforeTargetAccess() {
        when(permissionGuard.requireEditor(actor)).thenReturn(null);
        denied(List.of(permissionGuard));
    }

    @Test
    void wrongActorReceiptDeniedBeforeTargetAccess() {
        when(permissionGuard.requireEditor(actor)).thenReturn(UUID.randomUUID());
        denied(List.of(permissionGuard));
    }

    @Test
    void identitySwitchDuringProviderCallDeniedBeforeTargetAccess() {
        when(permissionGuard.requireEditor(actor))
                .thenAnswer(
                        invocation -> {
                            login(UUID.randomUUID());
                            return actor;
                        });
        denied(List.of(permissionGuard));
    }

    private void denied(List<AttrTemplatePermissionGuard> providers) {
        var service = new AttrTemplateCreationService(templates, List.of(classGuard), providers);
        assertThatThrownBy(
                        () ->
                                service.create(
                                        "CODE",
                                        "模板",
                                        "EQUIP_CLASS",
                                        UUID.randomUUID().toString(),
                                        null,
                                        null))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status()).isEqualTo(HttpStatus.FORBIDDEN));
        verifyNoInteractions(templates, classGuard);
    }

    private void login(UUID userId) {
        var principal = new UserPrincipal(userId, null, null, "受控用户", false, List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(
                                principal, "", principal.getAuthorities()));
    }
}
