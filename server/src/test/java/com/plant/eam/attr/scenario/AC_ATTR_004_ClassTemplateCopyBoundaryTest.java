package com.plant.eam.attr.scenario;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.plant.eam.attr.app.AttrTemplateService;
import com.plant.eam.attr.app.ClassTemplateBindingService;
import com.plant.eam.attr.spi.AttrClassBindingGuard;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.ObjectMapper;

@DisplayName("AC-ATTR-004 子类复制缺守卫及身份切换失败关闭，受控API")
class AC_ATTR_004_ClassTemplateCopyBoundaryTest {
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final AttrTemplateService templates = mock(AttrTemplateService.class);
    final AttrClassBindingGuard guard = mock(AttrClassBindingGuard.class);
    final UUID source = UUID.randomUUID(), target = UUID.randomUUID();

    @BeforeEach
    void login() {
        loginAs(UUID.randomUUID());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    void loginAs(UUID actor) {
        var p = new UserPrincipal(actor, null, null, "受控身份", false, List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(p, null, List.of()));
    }

    ClassTemplateBindingService service(List<AttrClassBindingGuard> guards) {
        return new ClassTemplateBindingService(
                jdbc, templates, new ObjectMapper(), new Ids(Clock.systemUTC()), guards);
    }

    @Test
    void missingAndAmbiguousGuardDoNotReadOrWrite() {
        assertThatThrownBy(() -> service(List.of()).copyPublished(source, 0, target))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service(List.of(guard, guard)).copyPublished(source, 0, target))
                .isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc, templates, guard);
    }

    @Test
    void identitySwitchInSourceGuardDoesNotReadOrWrite() {
        doAnswer(
                        call -> {
                            loginAs(UUID.randomUUID());
                            return null;
                        })
                .when(guard)
                .requireReadableSource(null);
        assertThatThrownBy(() -> service(List.of(guard)).copyPublished(source, 0, target))
                .isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc, templates);
    }
}
