package com.plant.eam.iam.app;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.iam.api.CredentialVerificationApi;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.domain.IamErrors;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

@DisplayName("设置快速登录 PIN 时复核当前口令")
class MobilePinReauthenticationTest {

    @Test
    @DisplayName("当前口令错误时拒绝写入 PIN 并只审计拒绝原因")
    void rejectsPinChangeWhenCurrentPasswordIsWrong() {
        UUID userId = UUID.fromString("0192c20a-7b7d-7000-8000-000000000020");
        CredentialVerificationApi credentials = mock(CredentialVerificationApi.class);
        when(credentials.verifyCurrentPassword("wrong-password")).thenReturn(false);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
        CurrentUserApi currentUser = mock(CurrentUserApi.class);
        when(currentUser.current())
                .thenReturn(new CurrentUser(userId, "operator", null, null, false, List.of()));
        AuditApi audit = mock(AuditApi.class);
        MobileCredentialService service =
                new MobileCredentialService(
                        jdbc,
                        passwordEncoder,
                        credentials,
                        currentUser,
                        mock(com.plant.eam.config.api.ParamApi.class),
                        audit,
                        java.time.Clock.systemUTC());

        assertThatThrownBy(() -> service.setCurrentPin("wrong-password", "123456"))
                .isInstanceOf(com.plant.eam.common.api.BizException.class)
                .extracting(exception -> ((com.plant.eam.common.api.BizException) exception).code())
                .isEqualTo(IamErrors.CURRENT_PASSWORD_INVALID.code());

        verify(jdbc, never()).update(any(String.class), any(Object[].class));
        verify(passwordEncoder, never()).encode(any(String.class));
        verify(audit)
                .log(
                        argThat(
                                command ->
                                        "iam.user.pin.set".equals(command.action())
                                                && command.summary().contains("拒绝")
                                                && !command.detail()
                                                        .toString()
                                                        .contains("wrong-password")
                                                && !command.detail()
                                                        .toString()
                                                        .contains("123456")));
    }
}
