package com.plant.eam.app

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.StringWriter
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Security
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Date

internal object TestCertificates {
    fun privateRootPem(): String = issuedTerminalChain().rootPem

    fun issuedTerminalChain(
        now: Instant = Instant.parse("2026-10-01T00:00:00Z"),
        leafNotAfter: Instant = Instant.parse("2027-10-01T00:00:00Z"),
        clientAuth: Boolean = true,
        leafIsCa: Boolean = false,
    ): IssuedTerminalChain {
        ensureBc()
        val rootKeys = ecKeyPair()
        val intermediateKeys = ecKeyPair()
        val leafKeys = ecKeyPair()
        val rootName = X500Name("CN=WP-1.17 synthetic root")
        val intermediateName = X500Name("CN=WP-1.17 synthetic intermediate")
        val leafName = X500Name("CN=WP-1.17 synthetic terminal")
        val root =
            issue(
                issuer = rootName,
                serial = 117,
                notBefore = now.minusSeconds(86_400),
                notAfter = Instant.parse("2035-10-01T00:00:00Z"),
                subject = rootName,
                publicKey = rootKeys,
                signingKey = rootKeys,
                ca = true,
                keyUsage = KeyUsage.keyCertSign or KeyUsage.cRLSign,
            )
        val intermediate =
            issue(
                issuer = rootName,
                serial = 118,
                notBefore = now.minusSeconds(86_400),
                notAfter = Instant.parse("2030-10-01T00:00:00Z"),
                subject = intermediateName,
                publicKey = intermediateKeys,
                signingKey = rootKeys,
                ca = true,
                keyUsage = KeyUsage.keyCertSign or KeyUsage.cRLSign,
            )
        val leaf =
            issue(
                issuer = intermediateName,
                serial = 119,
                notBefore = now.minusSeconds(86_400),
                notAfter = leafNotAfter,
                subject = leafName,
                publicKey = leafKeys,
                signingKey = intermediateKeys,
                ca = leafIsCa,
                keyUsage = if (leafIsCa) KeyUsage.keyCertSign else KeyUsage.digitalSignature,
                clientAuth = clientAuth,
            )
        return IssuedTerminalChain(
            root = root,
            rootPem = pem(root),
            intermediate = intermediate,
            leaf = leaf,
            leafPublicKey = leafKeys.public,
            leafPem = pem(leaf),
            chainPem = pem(intermediate),
            fingerprint = fingerprint(leaf),
        )
    }

    private fun issue(
        issuer: X500Name,
        serial: Long,
        notBefore: Instant,
        notAfter: Instant,
        subject: X500Name,
        publicKey: KeyPair,
        signingKey: KeyPair,
        ca: Boolean,
        keyUsage: Int,
        clientAuth: Boolean = true,
    ): X509Certificate {
        val builder =
            JcaX509v3CertificateBuilder(
                issuer,
                BigInteger.valueOf(serial),
                Date.from(notBefore),
                Date.from(notAfter),
                subject,
                publicKey.public,
            ).addExtension(Extension.basicConstraints, true, BasicConstraints(ca))
                .addExtension(Extension.keyUsage, true, KeyUsage(keyUsage))
        if (subject != issuer && !ca) {
            builder.addExtension(
                Extension.extendedKeyUsage,
                false,
                ExtendedKeyUsage(if (clientAuth) KeyPurposeId.id_kp_clientAuth else KeyPurposeId.id_kp_serverAuth),
            )
        }
        val signed =
            builder.build(
                JcaContentSignerBuilder("SHA256withECDSA")
                    .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                    .build(signingKey.private),
            )
        return JcaX509CertificateConverter()
            .setProvider(BouncyCastleProvider.PROVIDER_NAME)
            .getCertificate(signed)
    }

    private fun ecKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"))
            generateKeyPair()
        }

    private fun pem(certificate: X509Certificate): String =
        StringWriter()
            .also { writer ->
                JcaPEMWriter(writer).use { it.writeObject(certificate) }
            }.toString()

    private fun fingerprint(certificate: X509Certificate): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(certificate.encoded)
            .joinToString("") { "%02x".format(it) }

    private fun ensureBc() {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(BouncyCastleProvider())
        }
    }
}

internal data class IssuedTerminalChain(
    val root: X509Certificate,
    val rootPem: String,
    val intermediate: X509Certificate,
    val leaf: X509Certificate,
    val leafPublicKey: java.security.PublicKey,
    val leafPem: String,
    val chainPem: String,
    val fingerprint: String,
)
