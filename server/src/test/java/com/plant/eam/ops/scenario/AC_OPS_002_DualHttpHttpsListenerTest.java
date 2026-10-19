package com.plant.eam.ops.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.EamServerConfiguration;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Date;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.util.StreamUtils;

class AC_OPS_002_DualHttpHttpsListenerTest {

    @TempDir Path tempDirectory;

    @Test
    @DisplayName("AC-OPS-002 内网 HTTP 回环且 DMZ HTTPS 验证外部 PEM 证书")
    void 内网和DMZ监听按部署契约隔离并且证书缺失时失败关闭() throws Exception {
        var assertions = new Assertions();
        var mainConfiguration = loadYaml(new ClassPathResource("application.yml"));
        assertions.equal(mainConfiguration.getProperty("server.address"), "127.0.0.1");
        assertions.equal(mainConfiguration.getProperty("server.port"), "8080");

        var productionConfiguration =
                loadYaml(new FileSystemResource("src/main/resources/application-prod.yml.sample"));
        assertions.equal(
                productionConfiguration.getProperty("eam.deployment.dmz-https.enabled"), "true");
        assertions.equal(
                productionConfiguration.getProperty("eam.deployment.dmz-https.address"), "0.0.0.0");
        assertions.equal(
                productionConfiguration.getProperty("eam.deployment.dmz-https.port"), "8443");
        assertions.equal(
                productionConfiguration.getProperty("eam.deployment.dmz-https.certificate-file"),
                "C:/EAM/certs/server.crt");
        assertions.equal(
                productionConfiguration.getProperty("eam.deployment.dmz-https.private-key-file"),
                "C:/EAM/certs/server.key");

        new ApplicationContextRunner()
                .withUserConfiguration(EamServerConfiguration.class)
                .run(
                        context ->
                                assertions.check(
                                        context.getBeansOfType(WebServerFactoryCustomizer.class)
                                                .isEmpty(),
                                        "未启用 DMZ 监听时不得添加外部连接器"));

        var identity = createIdentity();
        var certificatePath = tempDirectory.resolve("server.crt");
        var keyPath = tempDirectory.resolve("server.key");
        writePem(certificatePath, "CERTIFICATE", identity.certificate().getEncoded());
        writePem(keyPath, "PRIVATE KEY", identity.keyPair().getPrivate().getEncoded());

        new ApplicationContextRunner()
                .withUserConfiguration(EamServerConfiguration.class)
                .withPropertyValues(
                        "eam.deployment.dmz-https.enabled=true",
                        "eam.deployment.dmz-https.address=127.0.0.1",
                        "eam.deployment.dmz-https.port=0",
                        "eam.deployment.dmz-https.certificate-file=" + certificatePath,
                        "eam.deployment.dmz-https.private-key-file=" + keyPath)
                .run(
                        context -> {
                            assertions.check(context.isActive(), "已启用的 DMZ 连接器配置必须能创建");
                            var customizers =
                                    context.getBeansOfType(WebServerFactoryCustomizer.class);
                            assertions.equal(customizers.size(), 1);
                            var configuredFactory = new TomcatServletWebServerFactory();
                            for (WebServerFactoryCustomizer customizer : customizers.values()) {
                                customizer.customize(configuredFactory);
                            }
                            assertions.equal(configuredFactory.getAdditionalConnectors().size(), 1);
                            var configuredConnector =
                                    configuredFactory.getAdditionalConnectors().iterator().next();
                            assertions.equal(configuredConnector.getPort(), 0);
                            assertions.equal(configuredConnector.getSecure(), true);
                        });

        var connector =
                EamServerConfiguration.createDmzHttpsConnector(
                        0, "127.0.0.1", certificatePath, keyPath);
        var factory = new TomcatServletWebServerFactory();
        factory.setAddress(InetAddress.getLoopbackAddress());
        factory.setPort(0);
        factory.addAdditionalConnectors(connector);
        factory.addInitializers(
                servletContext -> {
                    var servlet =
                            servletContext.addServlet(
                                    "ops-health",
                                    new jakarta.servlet.http.HttpServlet() {
                                        @Override
                                        protected void doGet(
                                                jakarta.servlet.http.HttpServletRequest request,
                                                jakarta.servlet.http.HttpServletResponse response)
                                                throws java.io.IOException {
                                            response.setStatus(200);
                                            response.getWriter().write("UP");
                                        }
                                    });
                    servlet.addMapping("/actuator/health");
                });

        WebServer webServer = factory.getWebServer();
        try {
            webServer.start();
            assertions.equal(connector.getLocalPort() > 0, true);
            assertions.equal(connector.getSecure(), true);
            assertions.equal(connector.getScheme(), "https");
            assertions.equal(connector.findSslHostConfigs().length, 1);
            assertions.equal(
                    connector.findSslHostConfigs()[0].getCertificateVerification().name(), "NONE");
            var certificate = connector.findSslHostConfigs()[0].getCertificates().iterator().next();
            assertions.equal(certificate.getCertificateFile(), certificatePath.toString());
            assertions.equal(certificate.getCertificateKeyFile(), keyPath.toString());

            var trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
            trustStore.load(null, null);
            trustStore.setCertificateEntry("synthetic-server", identity.certificate());
            var trustManagers =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trustManagers.init(trustStore);
            var clientTls = SSLContext.getInstance("TLS");
            clientTls.init(null, trustManagers.getTrustManagers(), new SecureRandom());
            var connection =
                    (HttpsURLConnection)
                            new URL(
                                            "https://localhost:"
                                                    + connector.getLocalPort()
                                                    + "/actuator/health")
                                    .openConnection();
            connection.setSSLSocketFactory(clientTls.getSocketFactory());
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            try {
                assertions.equal(connection.getResponseCode(), 200);
                try (InputStream body = connection.getInputStream()) {
                    assertions.equal(StreamUtils.copyToString(body, StandardCharsets.UTF_8), "UP");
                }
            } finally {
                connection.disconnect();
            }
        } finally {
            webServer.stop();
        }

        assertThatThrownBy(
                        () ->
                                EamServerConfiguration.createDmzHttpsConnector(
                                        8443,
                                        "0.0.0.0",
                                        tempDirectory.resolve("missing.crt"),
                                        keyPath))
                .hasMessageContaining("DMZ HTTPS 证书或私钥文件不可用");
        assertions.add();
        assertThatThrownBy(
                        () ->
                                EamServerConfiguration.createDmzHttpsConnector(
                                        8443,
                                        "0.0.0.0",
                                        certificatePath,
                                        tempDirectory.resolve("missing.key")))
                .hasMessageContaining("DMZ HTTPS 证书或私钥文件不可用");
        assertions.add();
        assertThatThrownBy(
                        () ->
                                EamServerConfiguration.createDmzHttpsConnector(
                                        8443, "127.0.0.1", certificatePath, keyPath))
                .hasMessageContaining("DMZ HTTPS 监听配置无效");
        assertions.add();
        assertThatThrownBy(
                        () ->
                                EamServerConfiguration.createDmzHttpsConnector(
                                        0, "0.0.0.0", certificatePath, keyPath))
                .hasMessageContaining("DMZ HTTPS 监听配置无效");
        assertions.add();
        System.out.println(
                "PASS: AC-OPS-002 dual HTTP/HTTPS listener contract ("
                        + assertions.count()
                        + " assertions)");
    }

    private static java.util.Properties loadYaml(Resource resource) {
        var factory = new YamlPropertiesFactoryBean();
        factory.setResources(resource);
        return java.util.Objects.requireNonNull(factory.getObject());
    }

    private static TestIdentity createIdentity() throws Exception {
        var keyPairGenerator = KeyPairGenerator.getInstance("RSA");
        keyPairGenerator.initialize(2048);
        KeyPair keyPair = keyPairGenerator.generateKeyPair();
        var subject = new X500Name("CN=localhost");
        var now = System.currentTimeMillis();
        X509v3CertificateBuilder builder =
                new JcaX509v3CertificateBuilder(
                        subject,
                        new BigInteger(128, new SecureRandom()),
                        new Date(now - 1000),
                        new Date(now + 60_000),
                        subject,
                        keyPair.getPublic());
        builder.addExtension(
                Extension.subjectAlternativeName,
                false,
                new GeneralNames(new GeneralName(GeneralName.dNSName, "localhost")));
        ContentSigner signer =
                new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate());
        X509Certificate certificate =
                new JcaX509CertificateConverter().getCertificate(builder.build(signer));
        certificate.verify(keyPair.getPublic());
        return new TestIdentity(keyPair, certificate);
    }

    private static void writePem(Path path, String label, byte[] contents) throws Exception {
        String body = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(contents);
        Files.writeString(
                path,
                "-----BEGIN " + label + "-----\n" + body + "\n-----END " + label + "-----\n",
                StandardCharsets.US_ASCII);
    }

    private record TestIdentity(KeyPair keyPair, X509Certificate certificate) {}

    private static final class Assertions {
        private int count;

        void equal(Object actual, Object expected) {
            count++;
            assertThat(actual).isEqualTo(expected);
        }

        void check(boolean condition, String message) {
            count++;
            assertThat(condition).as(message).isTrue();
        }

        int count() {
            return count;
        }

        void add() {
            count++;
        }
    }
}
