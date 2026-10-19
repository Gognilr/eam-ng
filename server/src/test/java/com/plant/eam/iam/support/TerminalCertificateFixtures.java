package com.plant.eam.iam.support;

import java.io.StringWriter;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder;

/** Ephemeral in-memory CA and CSR material for terminal certificate scenario tests only. */
public final class TerminalCertificateFixtures {

    private static final SecureRandom RANDOM = new SecureRandom();

    private TerminalCertificateFixtures() {}

    public static Authority newAuthority() {
        return newAuthority(365);
    }

    public static Authority newAuthority(int intermediateValidityDays) {
        try {
            KeyPair rootKey = keyPair();
            X500Name rootName = new X500Name("CN=WP-1.15 Test Root");
            X509Certificate rootCert =
                    issue(rootName, rootName, rootKey.getPublic(), rootKey, true, 31536000L);

            KeyPair intermediateKey = keyPair();
            X500Name intermediateName = new X500Name("CN=WP-1.15 Test Intermediate");
            X509Certificate intermediateCert =
                    issue(
                            rootName,
                            intermediateName,
                            intermediateKey.getPublic(),
                            rootKey,
                            true,
                            intermediateValidityDays * 86400L);

            return new Authority(
                    rootCert,
                    intermediateCert,
                    intermediateKey,
                    pem(rootCert),
                    pem(intermediateCert),
                    pkcs8Pem(intermediateKey.getPrivate().getEncoded()),
                    fingerprint(rootCert));
        } catch (Exception exception) {
            throw new IllegalStateException("生成内存测试 CA 失败", exception);
        }
    }

    public static KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    public static String csr(KeyPair pair) {
        try {
            X500Name requestSubject = new X500Name("CN=client-controlled-subject");
            ContentSigner signer =
                    new JcaContentSignerBuilder("SHA256withECDSA").build(pair.getPrivate());
            PKCS10CertificationRequest request =
                    new JcaPKCS10CertificationRequestBuilder(requestSubject, pair.getPublic())
                            .build(signer);
            return pem(request);
        } catch (Exception exception) {
            throw new IllegalStateException("生成内存测试 CSR 失败", exception);
        }
    }

    public static X509Certificate certificate(String pem) {
        try {
            var parser = new org.bouncycastle.openssl.PEMParser(new java.io.StringReader(pem));
            Object object = parser.readObject();
            if (!(object instanceof X509CertificateHolder holder))
                throw new IllegalArgumentException("不是 X.509 证书");
            return new JcaX509CertificateConverter().getCertificate(holder);
        } catch (Exception exception) {
            throw new IllegalArgumentException("解析测试证书失败", exception);
        }
    }

    public static String fingerprint(X509Certificate certificate) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
        } catch (Exception exception) {
            throw new IllegalStateException("计算测试证书指纹失败", exception);
        }
    }

    private static X509Certificate issue(
            X500Name issuer,
            X500Name subject,
            java.security.PublicKey publicKey,
            KeyPair signer,
            boolean isCa,
            long validitySeconds)
            throws Exception {
        Instant now = Instant.now();
        BigInteger serial = new BigInteger(159, RANDOM).setBit(158);
        var builder =
                new JcaX509v3CertificateBuilder(
                        issuer,
                        serial,
                        Date.from(now.minusSeconds(60)),
                        Date.from(now.plusSeconds(validitySeconds)),
                        subject,
                        publicKey);
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(isCa));
        if (isCa) {
            builder.addExtension(
                    Extension.keyUsage,
                    true,
                    new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
        }
        ContentSigner contentSigner =
                new JcaContentSignerBuilder("SHA256withECDSA").build(signer.getPrivate());
        return new JcaX509CertificateConverter().getCertificate(builder.build(contentSigner));
    }

    private static String pem(Object value) throws Exception {
        StringWriter writer = new StringWriter();
        try (JcaPEMWriter pemWriter = new JcaPEMWriter(writer)) {
            pemWriter.writeObject(value);
        }
        return writer.toString();
    }

    private static String pkcs8Pem(byte[] encoded) {
        String body = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(encoded);
        return "-----BEGIN PRIVATE KEY-----\n" + body + "\n-----END PRIVATE KEY-----\n";
    }

    public record Authority(
            X509Certificate rootCertificate,
            X509Certificate intermediateCertificate,
            KeyPair intermediateKey,
            String rootCertificatePem,
            String intermediateCertificatePem,
            String intermediatePrivateKeyPem,
            String rootFingerprint) {}
}
