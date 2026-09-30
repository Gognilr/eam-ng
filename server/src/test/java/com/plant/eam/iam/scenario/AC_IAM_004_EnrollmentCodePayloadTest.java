package com.plant.eam.iam.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.app.EnrollmentCodePayload;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AC-IAM-004 注册二维码地址必须来自受控部署配置")
class AC_IAM_004_EnrollmentCodePayloadTest {

    @Test
    @DisplayName("使用部署显式提供的 HTTPS 地址，不读取请求 Host")
    void buildsPayloadFromConfiguredHttpsAddress() {
        assertThat(EnrollmentCodePayload.build("https://eam.intra.example/entry/", "opaque-code"))
                .isEqualTo("EAM1:ENROLL:https://eam.intra.example/entry:opaque-code");
    }

    @Test
    @DisplayName("未配置、非 HTTPS 或包含用户凭据和查询参数的地址均拒绝生成")
    void refusesUntrustedEnrollmentAddresses() {
        for (String value :
                new String[] {
                    "",
                    "http://eam.intra.example",
                    "//eam.intra.example",
                    "https://user@eam.intra.example",
                    "https://eam.intra.example?host=attacker"
                }) {
            assertThatThrownBy(() -> EnrollmentCodePayload.build(value, "opaque-code"))
                    .isInstanceOf(BizException.class);
        }
    }
}
