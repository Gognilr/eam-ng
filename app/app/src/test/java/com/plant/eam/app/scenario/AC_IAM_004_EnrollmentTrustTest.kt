@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.TestCertificates
import com.plant.eam.app.security.EnrollmentQrParser
import com.plant.eam.app.security.EnrollmentTrustConfig
import com.plant.eam.app.security.EnrollmentTrustPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("AC-IAM-004 注册仅连接部署配置的 HTTPS 地址和私有根")
class AC_IAM_004_EnrollmentTrustTest {
    @Test
    fun `缺少根证书地址不匹配或使用明文 HTTP 时失败关闭`() {
        assertThrows(IllegalStateException::class.java) {
            EnrollmentTrustPolicy(EnrollmentTrustConfig("https://eam.plant.invalid", null)).validate("https://eam.plant.invalid")
        }
        assertThrows(IllegalArgumentException::class.java) {
            EnrollmentTrustPolicy(EnrollmentTrustConfig("https://eam.plant.invalid", TestCertificates.privateRootPem()))
                .validate("https://attacker.invalid")
        }
        assertThrows(IllegalArgumentException::class.java) {
            EnrollmentTrustPolicy(EnrollmentTrustConfig("https://eam.plant.invalid", TestCertificates.privateRootPem()))
                .validate("http://eam.plant.invalid")
        }
    }

    @Test
    fun `只允许和部署 origin 完全一致的注册地址`() {
        val trust = EnrollmentTrustPolicy(EnrollmentTrustConfig("https://eam.plant.invalid:8443", TestCertificates.privateRootPem()))
        assertTrue(trust.validate("https://eam.plant.invalid:8443"))
        assertTrue(trust.validate("https://eam.plant.invalid:8443/mobile"))
        assertThrows(IllegalArgumentException::class.java) { trust.validate("https://eam.plant.invalid") }
    }

    @Test
    fun `注册码只从可信二维码提取且不把扫描地址作为网络目标`() {
        val trust = EnrollmentTrustPolicy(EnrollmentTrustConfig("https://eam.plant.invalid:8443", TestCertificates.privateRootPem()))
        val parsed = EnrollmentQrParser.parse("EAM1:ENROLL:https://eam.plant.invalid:8443/mobile:${"A".repeat(43)}", trust)

        assertEquals("https://eam.plant.invalid:8443/mobile", parsed.scannedAddress)
        assertEquals("A".repeat(43), parsed.code)
        assertThrows(IllegalArgumentException::class.java) {
            EnrollmentQrParser.parse("EAM1:ENROLL:https://attacker.invalid:${"A".repeat(43)}", trust)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EnrollmentQrParser.parse("EAM1:ENROLL:https://eam.plant.invalid:8443:bad", trust)
        }
    }
}
