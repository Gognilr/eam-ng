package com.plant.eam.app.security

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.PublicKey
import java.security.cert.CertPathValidator
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.time.Clock
import java.util.Date

/** 验证服务端签发响应后才允许将终端证书链写入 Android Keystore。 */
class IssuedTerminalCertificateChainValidator(
    private val clock: Clock = Clock.systemUTC(),
) {
    fun validate(
        certificatePem: String,
        certificateChainPem: String,
        expectedFingerprint: String,
        expectedPublicKey: PublicKey,
        privateRoot: X509Certificate,
    ): List<X509Certificate> =
        try {
            require(expectedFingerprint.matches(LOWERCASE_SHA256)) { "服务端证书指纹格式无效" }
            val leaf = parseSingle(certificatePem)
            val issuerCertificates = parseCertificates(certificateChainPem)
            val now = Date.from(clock.instant())

            leaf.checkValidity(now)
            require(leaf.basicConstraints < 0) { "终端证书不得拥有 CA 权限" }
            require(leaf.publicKey.encoded.contentEquals(expectedPublicKey.encoded)) { "签发证书公钥与本地密钥不匹配" }
            require(leaf.extendedKeyUsage?.contains(CLIENT_AUTH_EKU) == true) { "终端证书缺少 clientAuth 用途" }
            val leafKeyUsage = leaf.keyUsage
            require(leafKeyUsage != null && leafKeyUsage.getOrNull(DIGITAL_SIGNATURE_BIT) == true) { "终端证书不允许数字签名" }
            require(fingerprint(leaf) == expectedFingerprint) { "服务端证书指纹与证书不匹配" }

            validateRoot(privateRoot, now)
            val path = buildCertificatePath(leaf, issuerCertificates, privateRoot, now)
            val certPath = CertificateFactory.getInstance(X509_TYPE).generateCertPath(path)
            val parameters =
                PKIXParameters(setOf(TrustAnchor(privateRoot, null))).apply {
                    date = now
                    isRevocationEnabled = false
                }
            CertPathValidator.getInstance(PKIX_ALGORITHM).validate(certPath, parameters)
            path.toList()
        } catch (exception: IllegalArgumentException) {
            throw exception
        } catch (exception: Exception) {
            throw IllegalArgumentException("终端证书链验证失败", exception)
        }

    private fun buildCertificatePath(
        leaf: X509Certificate,
        presentedChain: List<X509Certificate>,
        privateRoot: X509Certificate,
        now: Date,
    ): List<X509Certificate> {
        val remaining = presentedChain.toMutableList()
        val seen = mutableSetOf<String>()
        val path = mutableListOf<X509Certificate>()
        var current = leaf

        while (true) {
            require(seen.add(fingerprint(current))) { "终端证书链包含循环" }
            path += current
            if (current.issuerX500Principal == privateRoot.subjectX500Principal) {
                current.verify(privateRoot.publicKey)
                break
            }

            val candidates = remaining.filter { it.subjectX500Principal == current.issuerX500Principal }
            require(candidates.size == 1) { "终端证书链缺少唯一签发 CA" }
            val issuer = candidates.single()
            issuer.checkValidity(now)
            require(issuer.basicConstraints >= 0) { "终端证书链包含非 CA 签发者" }
            val issuerKeyUsage = issuer.keyUsage
            require(issuerKeyUsage != null && issuerKeyUsage.getOrNull(KEY_CERT_SIGN_BIT) == true) {
                "终端证书链 CA 不允许签发证书"
            }
            current.verify(issuer.publicKey)
            remaining.remove(issuer)
            current = issuer
        }

        require(remaining.isEmpty()) { "终端证书链包含未使用证书或根证书副本" }
        return path
    }

    private fun validateRoot(
        root: X509Certificate,
        now: Date,
    ) {
        root.checkValidity(now)
        require(root.basicConstraints >= 0) { "部署信任锚必须是 CA 证书" }
        require(root.issuerX500Principal == root.subjectX500Principal) { "部署信任锚必须是自签名根证书" }
        val keyUsage = root.keyUsage
        require(keyUsage == null || keyUsage.getOrNull(KEY_CERT_SIGN_BIT) == true) { "部署信任锚不允许签发证书" }
        root.verify(root.publicKey)
    }

    private fun parseSingle(pem: String): X509Certificate {
        val certificates = parseCertificates(pem)
        require(certificates.size == 1) { "终端证书响应必须恰好包含一张证书" }
        return certificates.single()
    }

    private fun parseCertificates(pem: String): List<X509Certificate> {
        require(pem.isNotBlank()) { "终端证书或证书链不能为空" }
        val certificates =
            CertificateFactory
                .getInstance(X509_TYPE)
                .generateCertificates(ByteArrayInputStream(pem.toByteArray(Charsets.US_ASCII)))
                .map { certificate -> certificate as? X509Certificate ?: error("终端证书链包含非 X.509 证书") }
        require(certificates.isNotEmpty()) { "终端证书链不能为空" }
        require(certificates.map(::fingerprint).toSet().size == certificates.size) { "终端证书链包含重复证书" }
        return certificates
    }

    private fun fingerprint(certificate: X509Certificate): String =
        MessageDigest
            .getInstance(SHA_256)
            .digest(certificate.encoded)
            .joinToString("") { byte -> HEX_DIGITS[(byte.toInt() and 0xff) shr 4].toString() + HEX_DIGITS[byte.toInt() and 0x0f] }

    private companion object {
        const val CLIENT_AUTH_EKU = "1.3.6.1.5.5.7.3.2"
        const val DIGITAL_SIGNATURE_BIT = 0
        const val KEY_CERT_SIGN_BIT = 5
        const val X509_TYPE = "X.509"
        const val PKIX_ALGORITHM = "PKIX"
        const val SHA_256 = "SHA-256"
        const val HEX_DIGITS = "0123456789abcdef"
        val LOWERCASE_SHA256 = Regex("[0-9a-f]{64}")
    }
}
