package com.plant.eam.iam.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.domain.IamErrors;
import java.io.StringReader;
import java.io.StringWriter;
import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertPath;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x500.X500NameBuilder;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaContentVerifierProviderBuilder;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequest;
import org.springframework.stereotype.Component;

/** Validates an imported intermediate CA and issues constrained terminal client certificates. */
@Component
public final class DeviceCertificateAuthority {

    private static final String CLIENT_AUTH_OID = "1.3.6.1.5.5.7.3.2";
    private static final int KEY_USAGE_CERT_SIGN = 5; // hardcode-ok: X.509 KeyUsage 的证书签名位索引
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final BouncyCastleProvider BC = new BouncyCastleProvider();

    public ValidatedCa validate(
            String caCertificatePem,
            String chainPem,
            String pkcs8PrivateKeyPem,
            String expectedRootFingerprint,
            Instant now) {
        try {
            X509Certificate caCertificate = singleCertificate(caCertificatePem);
            List<X509Certificate> chain = certificates(chainPem);
            if (expectedRootFingerprint == null
                    || !expectedRootFingerprint.strip().matches("[0-9a-fA-F]{64}")) {
                throw caUnavailable();
            }
            X509Certificate root =
                    chain.stream()
                            .filter(
                                    certificate ->
                                            fingerprint(certificate)
                                                    .equalsIgnoreCase(
                                                            expectedRootFingerprint.strip()))
                            .findFirst()
                            .orElseThrow(DeviceCertificateAuthority::caUnavailable);
            if (root.getBasicConstraints() < 0
                    || !root.getIssuerX500Principal().equals(root.getSubjectX500Principal())) {
                throw caUnavailable();
            }
            root.checkValidity(Date.from(now));
            root.verify(root.getPublicKey());
            verifyCaExtensions(caCertificate, now);
            if (fingerprint(caCertificate).equalsIgnoreCase(expectedRootFingerprint.strip())) {
                throw caUnavailable();
            }
            PrivateKey privateKey = parsePkcs8PrivateKey(pkcs8PrivateKeyPem);
            verifyPrivateKeyMatches(caCertificate, privateKey);
            validateChain(caCertificate, chain, root, now);
            String normalizedChain = pemChain(certificatePath(caCertificate, chain, root));
            return new ValidatedCa(caCertificate, privateKey, normalizedChain);
        } catch (BizException exception) {
            throw exception;
        } catch (Exception exception) {
            throw caUnavailable();
        }
    }

    public IssuedCertificate issue(
            ValidatedCa ca, String csrPem, String deviceNo, Instant now, int maximumValidYears) {
        if (ca == null || deviceNo == null || deviceNo.isBlank() || maximumValidYears < 1) {
            throw new BizException(IamErrors.CA_UNAVAILABLE);
        }
        try {
            PKCS10CertificationRequest csr = parseCsr(csrPem);
            if (!csr.isSignatureValid(
                    new JcaContentVerifierProviderBuilder()
                            .setProvider(BC)
                            .build(csr.getSubjectPublicKeyInfo()))) {
                throw new BizException(IamErrors.DEVICE_CSR_INVALID);
            }
            var publicKey = new JcaPKCS10CertificationRequest(csr).setProvider(BC).getPublicKey();
            if (!isP256(publicKey)) throw new BizException(IamErrors.DEVICE_CSR_INVALID);

            Instant notBefore = now;
            Instant requestedEnd =
                    now.atZone(java.time.ZoneOffset.UTC)
                            .plus(maximumValidYears, ChronoUnit.YEARS)
                            .toInstant();
            Instant notAfter =
                    requestedEnd.isBefore(ca.certificate().getNotAfter().toInstant())
                            ? requestedEnd
                            : ca.certificate().getNotAfter().toInstant();
            if (!notAfter.isAfter(notBefore)
                    || notBefore.isBefore(ca.certificate().getNotBefore().toInstant())) {
                throw new BizException(IamErrors.CA_UNAVAILABLE);
            }

            BigInteger serial = new BigInteger(159, RANDOM).setBit(158);
            X500Name issuer =
                    X500Name.getInstance(ca.certificate().getSubjectX500Principal().getEncoded());
            X500NameBuilder subjectBuilder = new X500NameBuilder(BCStyle.INSTANCE);
            subjectBuilder.addRDN(BCStyle.CN, deviceNo);
            X500Name subject = subjectBuilder.build();
            JcaX509v3CertificateBuilder builder =
                    new JcaX509v3CertificateBuilder(
                            issuer,
                            serial,
                            Date.from(notBefore),
                            Date.from(notAfter),
                            subject,
                            publicKey);
            builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
            builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature));
            builder.addExtension(
                    Extension.extendedKeyUsage,
                    false,
                    new ExtendedKeyUsage(KeyPurposeId.id_kp_clientAuth));
            ContentSigner signer =
                    new JcaContentSignerBuilder("SHA256withECDSA")
                            .setProvider(BC)
                            .build(ca.privateKey());
            X509Certificate certificate =
                    new JcaX509CertificateConverter()
                            .setProvider(BC)
                            .getCertificate(builder.build(signer));
            certificate.verify(ca.certificate().getPublicKey());
            return new IssuedCertificate(
                    pem(certificate),
                    ca.chainPem(),
                    fingerprint(certificate),
                    certificate.getNotAfter().toInstant());
        } catch (BizException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BizException(IamErrors.DEVICE_CSR_INVALID);
        }
    }

    public static X509Certificate parseCertificate(String pem) {
        return singleCertificate(pem);
    }

    public static String fingerprint(X509Certificate certificate) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
        } catch (Exception exception) {
            throw new IllegalArgumentException("证书指纹计算失败", exception);
        }
    }

    private static void verifyCaExtensions(X509Certificate certificate, Instant now)
            throws Exception {
        certificate.checkValidity(Date.from(now));
        if (certificate.getBasicConstraints() < 0) throw caUnavailable();
        boolean[] usage = certificate.getKeyUsage();
        if (usage == null || usage.length <= KEY_USAGE_CERT_SIGN || !usage[KEY_USAGE_CERT_SIGN])
            throw caUnavailable();
        verifyP256(certificate.getPublicKey());
    }

    private static void validateChain(
            X509Certificate caCertificate,
            List<X509Certificate> providedChain,
            X509Certificate root,
            Instant now)
            throws Exception {
        List<X509Certificate> path = certificatePath(caCertificate, providedChain, root);
        CertPath certPath = CertificateFactory.getInstance("X.509").generateCertPath(path);
        PKIXParameters parameters = new PKIXParameters(Set.of(new TrustAnchor(root, null)));
        parameters.setDate(Date.from(now));
        parameters.setRevocationEnabled(false);
        CertPathValidator.getInstance("PKIX").validate(certPath, parameters);
    }

    private static List<X509Certificate> certificatePath(
            X509Certificate caCertificate,
            List<X509Certificate> providedChain,
            X509Certificate root)
            throws Exception {
        List<X509Certificate> path = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        X509Certificate current = caCertificate;
        while (true) {
            String currentFingerprint = fingerprint(current);
            if (!seen.add(currentFingerprint)) throw caUnavailable();
            path.add(current);
            if (current.getIssuerX500Principal().equals(root.getSubjectX500Principal())) {
                current.verify(root.getPublicKey());
                break;
            }
            javax.security.auth.x500.X500Principal issuerName = current.getIssuerX500Principal();
            X509Certificate issuer =
                    providedChain.stream()
                            .filter(
                                    candidate ->
                                            candidate.getSubjectX500Principal().equals(issuerName))
                            .findFirst()
                            .orElseThrow(DeviceCertificateAuthority::caUnavailable);
            if (fingerprint(issuer).equals(fingerprint(root))) throw caUnavailable();
            current.verify(issuer.getPublicKey());
            current = issuer;
        }
        return List.copyOf(path);
    }

    private static void verifyPrivateKeyMatches(X509Certificate certificate, PrivateKey privateKey)
            throws Exception {
        verifyP256(privateKey);
        byte[] challenge = new byte[32];
        RANDOM.nextBytes(challenge);
        Signature signer = Signature.getInstance("SHA256withECDSA", BC);
        signer.initSign(privateKey, RANDOM);
        signer.update(challenge);
        byte[] signature = signer.sign();
        Signature verifier = Signature.getInstance("SHA256withECDSA", BC);
        verifier.initVerify(certificate.getPublicKey());
        verifier.update(challenge);
        if (!verifier.verify(signature)) throw caUnavailable();
    }

    private static void verifyP256(java.security.Key key) throws Exception {
        if (!isP256(key)) throw caUnavailable();
    }

    private static boolean isP256(java.security.Key key) throws Exception {
        if (!(key instanceof ECKey ecKey)) return false;
        AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
        parameters.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec expected = parameters.getParameterSpec(ECParameterSpec.class);
        ECParameterSpec actual = ecKey.getParams();
        return actual != null
                && expected.getCurve().equals(actual.getCurve())
                && expected.getGenerator().equals(actual.getGenerator())
                && expected.getOrder().equals(actual.getOrder())
                && expected.getCofactor() == actual.getCofactor();
    }

    private static X509Certificate singleCertificate(String pem) {
        List<X509Certificate> certificates = certificates(pem);
        if (certificates.size() != 1) throw caUnavailable();
        return certificates.getFirst();
    }

    private static List<X509Certificate> certificates(String pem) {
        if (pem == null || pem.isBlank()) throw caUnavailable();
        List<X509Certificate> certificates = new ArrayList<>();
        try (PEMParser parser = new PEMParser(new StringReader(pem))) {
            Object value;
            while ((value = parser.readObject()) != null) {
                if (!(value instanceof X509CertificateHolder holder)) throw caUnavailable();
                certificates.add(
                        new JcaX509CertificateConverter().setProvider(BC).getCertificate(holder));
            }
        } catch (BizException exception) {
            throw exception;
        } catch (Exception exception) {
            throw caUnavailable();
        }
        if (certificates.isEmpty()) throw caUnavailable();
        return List.copyOf(certificates);
    }

    private static PrivateKey parsePkcs8PrivateKey(String pem) {
        if (pem == null || pem.isBlank()) throw caUnavailable();
        try (PEMParser parser = new PEMParser(new StringReader(pem))) {
            Object value = parser.readObject();
            if (!(value instanceof PrivateKeyInfo privateKeyInfo) || parser.readObject() != null) {
                throw caUnavailable();
            }
            return new JcaPEMKeyConverter().setProvider(BC).getPrivateKey(privateKeyInfo);
        } catch (BizException exception) {
            throw exception;
        } catch (Exception exception) {
            throw caUnavailable();
        }
    }

    private static PKCS10CertificationRequest parseCsr(String pem) {
        if (pem == null || pem.isBlank()) throw new BizException(IamErrors.DEVICE_CSR_INVALID);
        try (PEMParser parser = new PEMParser(new StringReader(pem))) {
            Object value = parser.readObject();
            if (!(value instanceof PKCS10CertificationRequest csr) || parser.readObject() != null) {
                throw new BizException(IamErrors.DEVICE_CSR_INVALID);
            }
            return csr;
        } catch (BizException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BizException(IamErrors.DEVICE_CSR_INVALID);
        }
    }

    private static String pem(Object value) throws Exception {
        StringWriter writer = new StringWriter();
        try (JcaPEMWriter pemWriter = new JcaPEMWriter(writer)) {
            pemWriter.writeObject(value);
        }
        return writer.toString();
    }

    private static String pemChain(List<X509Certificate> chain) throws Exception {
        StringWriter writer = new StringWriter();
        try (JcaPEMWriter pemWriter = new JcaPEMWriter(writer)) {
            for (X509Certificate certificate : chain) pemWriter.writeObject(certificate);
        }
        return writer.toString();
    }

    private static BizException caUnavailable() {
        return new BizException(IamErrors.CA_UNAVAILABLE);
    }

    public record ValidatedCa(
            X509Certificate certificate, PrivateKey privateKey, String chainPem) {}

    public record IssuedCertificate(
            String certificatePem, String chainPem, String fingerprint, Instant notAfter) {}
}
