package com.plant.eam.iam.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("App 首次登录口令变更路由限制")
class MobilePasswordChangeGateTest {

    @Test
    @DisplayName("必须修改口令时允许查看本人并提交 App 口令变更")
    void allowsOnlyRequiredMobilePasswordChangeRoutes() {
        assertThat(
                        IamSecurityConfiguration.allowedDuringPasswordChange(
                                "GET", "/mapi/v1/iam/auth/me", ""))
                .isTrue();
        assertThat(
                        IamSecurityConfiguration.allowedDuringPasswordChange(
                                "POST", "/mapi/v1/iam/auth/change-password", ""))
                .isTrue();
        assertThat(
                        IamSecurityConfiguration.allowedDuringPasswordChange(
                                "POST", "/mapi/v1/iam/auth/quick-login", ""))
                .isFalse();
        assertThat(
                        IamSecurityConfiguration.allowedDuringPasswordChange(
                                "POST", "/api/v1/iam/auth/set-pin", ""))
                .isFalse();
    }
}
