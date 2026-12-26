@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.TestCertificates
import com.plant.eam.app.security.IssuedTerminalCertificateChainValidator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@DisplayName("AC-IAM-004 Android 终端证书链：只安装匹配的企业签发 clientAuth 证书")
class AC_IAM_004_TerminalCertificateChainTest {
    private val now = Instant.parse("2026-10-01T00:00:00Z")
    private val validator = IssuedTerminalCertificateChainValidator(Clock.fixed(now, ZoneOffset.UTC))

    @Test
    @DisplayName("可信私有根、中间 CA、公钥、SHA-256 指纹和有效期均匹配时返回完整链")
    fun acceptsPrivateRootIssuedClientCertificate() {
        val issued = TestCertificates.issuedTerminalChain(now)

        val chain = validator.validate(issued.leafPem, issued.chainPem, issued.fingerprint, issued.leafPublicKey, issued.root)

        assertEquals(listOf(issued.leaf, issued.intermediate), chain)
    }

    @Test
    @DisplayName("响应指纹与证书不匹配时拒绝安装")
    fun rejectsFingerprintMismatch() {
        val issued = TestCertificates.issuedTerminalChain(now)
        val wrongFingerprint = "0".repeat(64)

        assertThrows(IllegalArgumentException::class.java) {
            validator.validate(issued.leafPem, issued.chainPem, wrongFingerprint, issued.leafPublicKey, issued.root)
        }
    }

    @Test
    @DisplayName("签发证书公钥与 Android Keystore 本地密钥不匹配时拒绝")
    fun rejectsPublicKeyMismatch() {
        val issued = TestCertificates.issuedTerminalChain(now)
        val otherKey =
            KeyPairGenerator.getInstance("EC").run {
                initialize(ECGenParameterSpec("secp256r1"))
                generateKeyPair().public
            }

        assertThrows(IllegalArgumentException::class.java) {
            validator.validate(issued.leafPem, issued.chainPem, issued.fingerprint, otherKey, issued.root)
        }
    }

    @Test
    @DisplayName("证书链不能回溯到本部署配置的私有根")
    fun rejectsCertificateFromDifferentRoot() {
        val issued = TestCertificates.issuedTerminalChain(now)
        val otherRoot = TestCertificates.issuedTerminalChain(now).root

        assertThrows(IllegalArgumentException::class.java) {
            validator.validate(issued.leafPem, issued.chainPem, issued.fingerprint, issued.leafPublicKey, otherRoot)
        }
    }

    @Test
    @DisplayName("已过期叶证书拒绝，且不接受非 clientAuth 叶证书")
    fun rejectsExpiredOrWrongPurposeLeaf() {
        val expired =
            TestCertificates.issuedTerminalChain(
                now = now.minusSeconds(86_400 * 400),
                leafNotAfter = now.minusSeconds(1),
            )
        val wrongPurpose = TestCertificates.issuedTerminalChain(now = now, clientAuth = false)

        assertThrows(IllegalArgumentException::class.java) {
            validator.validate(expired.leafPem, expired.chainPem, expired.fingerprint, expired.leafPublicKey, expired.root)
        }
        assertThrows(IllegalArgumentException::class.java) {
            validator.validate(
                wrongPurpose.leafPem,
                wrongPurpose.chainPem,
                wrongPurpose.fingerprint,
                wrongPurpose.leafPublicKey,
                wrongPurpose.root,
            )
        }
    }
}
