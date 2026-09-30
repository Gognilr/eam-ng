package com.plant.eam.iam.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.iam.app.DeviceCertificateAuthority;
import com.plant.eam.iam.domain.IamErrors;
import com.plant.eam.iam.support.TerminalCertificateFixtures;
import java.io.StringWriter;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Date;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AC-IAM-004 设备证书必须由受信中间 CA 签发")
class AC_IAM_004_DeviceCertificateIssuanceTest {

    private final DeviceCertificateAuthority authority = new DeviceCertificateAuthority();

    @Test
    @DisplayName("验证根指纹和 CA 链后，按服务器终端编号签发 P-256 客户端证书")
    void issuesTerminalCertificateFromTrustedIntermediate() throws Exception {
        var testCa = TerminalCertificateFixtures.newAuthority();
        Instant now = Instant.now();
        var ca =
                authority.validate(
                        testCa.intermediateCertificatePem(),
                        testCa.rootCertificatePem(),
                        testCa.intermediatePrivateKeyPem(),
                        testCa.rootFingerprint(),
                        now);

        var issued =
                authority.issue(
                        ca,
                        TerminalCertificateFixtures.csr(TerminalCertificateFixtures.keyPair()),
                        "TERM-001",
                        now,
                        2);
        var leaf = DeviceCertificateAuthority.parseCertificate(issued.certificatePem());

        assertThat(leaf.getSubjectX500Principal().getName()).isEqualTo("CN=TERM-001");
        assertThat(leaf.getBasicConstraints()).isEqualTo(-1);
        assertThat(leaf.getExtendedKeyUsage()).contains("1.3.6.1.5.5.7.3.2");
        assertThat(leaf.getNotAfter()).isBeforeOrEqualTo(ca.certificate().getNotAfter());
        leaf.verify(ca.certificate().getPublicKey());
        leaf.checkValidity(Date.from(now));
    }

    @Test
    @DisplayName("根指纹不匹配时不得接受中间 CA")
    void rejectsUnanchoredCa() {
        var testCa = TerminalCertificateFixtures.newAuthority();

        assertThatThrownBy(
                        () ->
                                authority.validate(
                                        testCa.intermediateCertificatePem(),
                                        testCa.rootCertificatePem(),
                                        testCa.intermediatePrivateKeyPem(),
                                        "0".repeat(64),
                                        Instant.now()))
                .isInstanceOf(com.plant.eam.common.api.BizException.class)
                .extracting(exception -> ((com.plant.eam.common.api.BizException) exception).code())
                .isEqualTo(IamErrors.CA_UNAVAILABLE.code());
    }

    @Test
    @DisplayName("证书和 PKCS#8 私钥不匹配时不得保存 CA")
    void rejectsMismatchedCaPrivateKey() throws Exception {
        var testCa = TerminalCertificateFixtures.newAuthority();
        java.security.PrivateKey otherPrivateKey =
                TerminalCertificateFixtures.keyPair().getPrivate();
        String otherPrivateKeyPem = pkcs8Pem(otherPrivateKey.getEncoded());

        assertThatThrownBy(
                        () ->
                                authority.validate(
                                        testCa.intermediateCertificatePem(),
                                        testCa.rootCertificatePem(),
                                        otherPrivateKeyPem,
                                        testCa.rootFingerprint(),
                                        Instant.now()))
                .isInstanceOf(com.plant.eam.common.api.BizException.class)
                .extracting(exception -> ((com.plant.eam.common.api.BizException) exception).code())
                .isEqualTo(IamErrors.CA_UNAVAILABLE.code());
    }

    @Test
    @DisplayName("拒绝格式无效或签名无效的终端 CSR")
    void rejectsInvalidCsr() {
        var testCa = TerminalCertificateFixtures.newAuthority();
        var ca =
                authority.validate(
                        testCa.intermediateCertificatePem(),
                        testCa.rootCertificatePem(),
                        testCa.intermediatePrivateKeyPem(),
                        testCa.rootFingerprint(),
                        Instant.now());

        assertThatThrownBy(() -> authority.issue(ca, "not-a-csr", "TERM-001", Instant.now(), 2))
                .isInstanceOf(com.plant.eam.common.api.BizException.class)
                .extracting(exception -> ((com.plant.eam.common.api.BizException) exception).code())
                .isEqualTo(IamErrors.DEVICE_CSR_INVALID.code());
    }

    @Test
    @DisplayName("CSR 使用非 P-256 密钥时按 CSR 无效拒绝")
    void rejectsCsrWithNonP256PublicKey() throws Exception {
        var testCa = TerminalCertificateFixtures.newAuthority();
        var ca =
                authority.validate(
                        testCa.intermediateCertificatePem(),
                        testCa.rootCertificatePem(),
                        testCa.intermediatePrivateKeyPem(),
                        testCa.rootFingerprint(),
                        Instant.now());
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var keyPair = generator.generateKeyPair();
        var request =
                new JcaPKCS10CertificationRequestBuilder(
                                new X500Name("CN=client-controlled-subject"), keyPair.getPublic())
                        .build(
                                new JcaContentSignerBuilder("SHA256withRSA")
                                        .build(keyPair.getPrivate()));
        StringWriter writer = new StringWriter();
        try (JcaPEMWriter pemWriter = new JcaPEMWriter(writer)) {
            pemWriter.writeObject(request);
        }

        assertThatThrownBy(
                        () -> authority.issue(ca, writer.toString(), "TERM-001", Instant.now(), 2))
                .isInstanceOf(com.plant.eam.common.api.BizException.class)
                .extracting(exception -> ((com.plant.eam.common.api.BizException) exception).code())
                .isEqualTo(IamErrors.DEVICE_CSR_INVALID.code());
    }

    private static String pkcs8Pem(byte[] encoded) {
        String body =
                java.util.Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(encoded);
        return "-----BEGIN PRIVATE KEY-----\n" + body + "\n-----END PRIVATE KEY-----\n";
    }
}
