package com.plant.eam;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.catalina.connector.Connector;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class EamServerConfiguration {

    @Bean
    @ConditionalOnProperty(
            prefix = "eam.deployment.dmz-https",
            name = "enabled",
            havingValue = "true")
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> dmzHttpsConnectorCustomizer(
            @Value("${eam.deployment.dmz-https.port}") int port,
            @Value("${eam.deployment.dmz-https.address}") String address,
            @Value("${eam.deployment.dmz-https.certificate-file}") String certificateFile,
            @Value("${eam.deployment.dmz-https.private-key-file}") String privateKeyFile) {
        Connector connector =
                createDmzHttpsConnector(
                        port, address, Path.of(certificateFile), Path.of(privateKeyFile));
        return factory -> factory.addAdditionalConnectors(connector);
    }

    public static Connector createDmzHttpsConnector(
            int port, String address, Path certificateFile, Path privateKeyFile) {
        boolean loopbackEphemeralTest =
                port == 0 && address != null && address.matches("127(?:\\.\\d{1,3}){3}");
        boolean productionListener =
                port == 8443 && "0.0.0.0".equals(address); // hardcode-ok: 08 第 1 节固定 DMZ 上游端口
        if ((!loopbackEphemeralTest && !productionListener) || !isAllowedBindAddress(address)) {
            throw new IllegalArgumentException("DMZ HTTPS 监听配置无效");
        }
        assertCertificateFile(certificateFile);
        assertCertificateFile(privateKeyFile);

        Connector connector = new Connector("org.apache.coyote.http11.Http11NioProtocol");
        connector.setPort(port);
        connector.setProperty("address", address);
        connector.setScheme("https");
        connector.setSecure(true);
        connector.setProperty("SSLEnabled", "true");

        SSLHostConfig sslHostConfig = new SSLHostConfig();
        sslHostConfig.setCertificateVerification("none");
        SSLHostConfigCertificate certificate =
                new SSLHostConfigCertificate(
                        sslHostConfig, SSLHostConfigCertificate.Type.UNDEFINED);
        certificate.setCertificateFile(certificateFile.toAbsolutePath().toString());
        certificate.setCertificateKeyFile(privateKeyFile.toAbsolutePath().toString());
        sslHostConfig.addCertificate(certificate);
        connector.addSslHostConfig(sslHostConfig);
        return connector;
    }

    private static boolean isAllowedBindAddress(String address) {
        if (address == null || address.isBlank()) {
            return false;
        }
        if (!"0.0.0.0".equals(address) && !address.matches("127(?:\\.\\d{1,3}){3}")) {
            return false;
        }
        try {
            return InetAddress.getByName(address).getHostAddress().equals(address);
        } catch (IOException exception) {
            return false;
        }
    }

    private static void assertCertificateFile(Path file) {
        if (file == null
                || !file.isAbsolute()
                || !Files.isRegularFile(file)
                || !Files.isReadable(file)) {
            throw new IllegalStateException("DMZ HTTPS 证书或私钥文件不可用");
        }
    }
}
