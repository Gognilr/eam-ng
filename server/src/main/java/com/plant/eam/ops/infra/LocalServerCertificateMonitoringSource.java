package com.plant.eam.ops.infra;

import com.plant.eam.iam.api.CertificateExpirySample;
import com.plant.eam.ops.spi.ServerCertificateMonitoringSource;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LocalServerCertificateMonitoringSource implements ServerCertificateMonitoringSource {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_KEY_CERT_SIGN_BIT = 5;

    // hardcode-ok: 64KiB/16块仅为公有材料解析技术预算，不是到期预警策略。
    private static final int MAX_BYTES = 65536;
    private static final int MAX_CERTIFICATES = 16;
    private static final Pattern PEM =
            Pattern.compile(
                    "\\s*(?:-----BEGIN CERTIFICATE-----[A-Za-z0-9+/=\\r\\n\\t ]+-----END CERTIFICATE-----\\s*)+");
    private final Clock clock;
    private final boolean appEnabled;
    private final String appPath;
    private final String internalPath;
    private final String dmzPath;

    public LocalServerCertificateMonitoringSource(
            Clock clock,
            @Value("${eam.deployment.dmz-https.enabled:false}") boolean appEnabled,
            @Value("${eam.deployment.dmz-https.certificate-file:}") String appPath,
            @Value("${eam.deployment.internal-proxy.certificate-file:}") String internalPath,
            @Value("${eam.deployment.dmz-proxy.certificate-file:}") String dmzPath) {
        this.clock = clock;
        this.appEnabled = appEnabled;
        this.appPath = appPath;
        this.internalPath = internalPath;
        this.dmzPath = dmzPath;
    }

    @Override
    public Map<String, CertificateExpirySample> samples() {
        return Map.of(
                "APP_HTTPS",
                appEnabled ? sample(appPath) : unavailable(),
                "INTERNAL_PROXY",
                sample(internalPath),
                "DMZ_PROXY",
                sample(dmzPath));
    }

    private CertificateExpirySample sample(String configuredPath) {
        // 规格：08第7节 / Q-328；只读取外部配置指定的本机公有证书，不取私钥或联网。
        if (configuredPath == null || configuredPath.isBlank()) return unavailable();
        try {
            Path path = Path.of(configuredPath);
            String text = path.toString();
            if (!path.isAbsolute() || text.startsWith("\\\\") || text.indexOf(':', 2) >= 0)
                return unavailable();
            path = path.normalize();
            for (Path parent = path.getParent(); parent != null; parent = parent.getParent()) {
                var attributes =
                        Files.readAttributes(
                                parent, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attributes.isDirectory()
                        || attributes.isSymbolicLink()
                        || attributes.isOther()) return unavailable();
            }
            var beforeRead =
                    Files.readAttributes(
                            path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!ordinary(beforeRead) || beforeRead.size() <= 0 || beforeRead.size() > MAX_BYTES)
                return unavailable();
            byte[] bytes;
            try (var stream =
                    Files.newInputStream(
                            path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                bytes = stream.readNBytes(MAX_BYTES + 1);
            }
            if (bytes.length == 0 || bytes.length > MAX_BYTES) return unavailable();
            var afterRead =
                    Files.readAttributes(
                            path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!ordinary(afterRead)
                    || beforeRead.size() != bytes.length
                    || afterRead.size() != bytes.length
                    || !beforeRead.lastModifiedTime().equals(afterRead.lastModifiedTime())
                    || !Objects.equals(beforeRead.fileKey(), afterRead.fileKey()))
                return unavailable();
            for (byte value : bytes) if (value < 0) return unavailable();
            String pem = new String(bytes, StandardCharsets.US_ASCII);
            int count = 0, index = 0;
            while ((index = pem.indexOf("-----BEGIN CERTIFICATE-----", index)) >= 0) {
                if (++count > MAX_CERTIFICATES) return unavailable();
                index++;
            }
            if (!PEM.matcher(pem).matches()) return unavailable();
            var certificates =
                    CertificateFactory.getInstance("X.509")
                            .generateCertificates(new ByteArrayInputStream(bytes))
                            .stream()
                            .map(value -> (X509Certificate) value)
                            .toList();
            if (certificates.isEmpty() || certificates.size() != count) return unavailable();
            var first = certificates.getFirst();
            if (first.getBasicConstraints() >= 0) return unavailable();
            var purposes = first.getExtendedKeyUsage();
            if (purposes != null && !purposes.contains("1.3.6.1.5.5.7.3.1")) return unavailable();
            var starts = first.getNotBefore().toInstant();
            var ends = first.getNotAfter().toInstant();
            for (int position = 0; position < certificates.size(); position++) {
                var certificate = certificates.get(position);
                var start = certificate.getNotBefore().toInstant();
                var end = certificate.getNotAfter().toInstant();
                if (!start.isBefore(end)) return unavailable();
                if (position > 0) {
                    boolean[] usage = certificate.getKeyUsage();
                    // hardcode-ok: X.509 KeyCertSign协议位5，不是业务策略。
                    if (certificate.getBasicConstraints() < 0
                            || usage == null
                            || usage.length <= PROTOCOL_KEY_CERT_SIGN_BIT
                            || !usage[5]) return unavailable();
                }
                if (start.isAfter(starts)) starts = start;
                if (end.isBefore(ends)) ends = end;
            }
            var observedAt = OffsetDateTime.now(clock);
            if (!starts.isBefore(ends) || starts.isAfter(observedAt.toInstant()))
                return unavailable();
            return new CertificateExpirySample(
                    "AVAILABLE",
                    OffsetDateTime.ofInstant(starts, ZoneOffset.UTC),
                    OffsetDateTime.ofInstant(ends, ZoneOffset.UTC),
                    observedAt);
        } catch (Exception exception) {
            return unavailable(); // 不输出路径、证书内容或原异常；不可用不假报正常。
        }
    }

    private boolean ordinary(BasicFileAttributes attributes) {
        return attributes.isRegularFile() && !attributes.isSymbolicLink() && !attributes.isOther();
    }

    private CertificateExpirySample unavailable() {
        return new CertificateExpirySample("UNAVAILABLE", null, null, OffsetDateTime.now(clock));
    }
}
