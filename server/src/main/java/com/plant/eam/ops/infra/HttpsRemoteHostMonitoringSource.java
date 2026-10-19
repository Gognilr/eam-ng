package com.plant.eam.ops.infra;

import com.plant.eam.config.api.ParamApi;
import com.plant.eam.ops.spi.RemoteHostMonitoringSample;
import com.plant.eam.ops.spi.RemoteHostMonitoringSource;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Q-382：受保护部署绑定->真实mTLS->严格状态->再次配置核验，无历史或模拟回退。 */
@Component
public final class HttpsRemoteHostMonitoringSource implements RemoteHostMonitoringSource {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_DECIMAL_DIGITS = 28;

    // hardcode-ok: 与.NET decimal互通的数值上限，不是告警策略默认值。
    private static final BigDecimal MAX_DECIMAL = new BigDecimal("79228162514264337593543950335");
    private final Environment environment;
    private final ParamApi parameters;
    private final ObjectProvider<SslBundles> bundles;
    private final Clock clock;
    private final RemoteHostMonitorStatusDecoder decoder;

    public HttpsRemoteHostMonitoringSource(
            Environment environment,
            ParamApi parameters,
            ObjectProvider<SslBundles> bundles,
            Clock clock) {
        this.environment = environment;
        this.parameters = parameters;
        this.bundles = bundles;
        this.clock = clock;
        this.decoder = new RemoteHostMonitorStatusDecoder(clock);
    }

    @Override
    public Optional<RemoteHostMonitoringSample> sample(HostRole role) {
        byte[] bytes = null;
        try {
            if (role == null) return Optional.empty();
            Bindings bindings = bindings();
            RawBinding raw = role == HostRole.BACKUP ? bindings.backup() : bindings.dmz();
            RawBinding other = role == HostRole.BACKUP ? bindings.dmz() : bindings.backup();
            RemoteHostMonitorEndpoint endpoint =
                    new RemoteHostMonitorEndpoint(
                            RemoteHostMonitorEndpoint.Role.valueOf(role.name()),
                                    URI.create(raw.uri()),
                            raw.sslBundle(), raw.peerCertificateSha256());
            if (other.uri() != null && endpoint.uri().toString().equalsIgnoreCase(other.uri())
                    || other.peerCertificateSha256() != null
                            && endpoint.peerCertificateSha256()
                                    .equalsIgnoreCase(other.peerCertificateSha256()))
                return Optional.empty();
            Policies policies = policies();
            BigDecimal threshold = positiveDecimal(policies.timeThreshold());
            int sampleAge = positiveInteger(policies.timeSampleAge(), 300);
            int statusAge = positiveInteger(policies.statusAge(), 86400);
            int diskThreshold = positiveInteger(policies.diskThreshold(), 100);
            SslBundles registry = bundles.getIfUnique();
            if (registry == null) return Optional.empty();
            bytes = new RemoteHostMonitorTransport(registry, clock).read(endpoint);
            RemoteHostMonitoringSample sample =
                    decoder.decode(
                            bytes, endpoint.role(), threshold, sampleAge, statusAge, diskThreshold);
            if (!bindings.equals(bindings())
                    || !policies.equals(policies())
                    || registry != bundles.getIfUnique()) return Optional.empty();
            return Optional.of(sample);
        } catch (Exception exception) {
            // 不返回端点、身份、证书或配置错误；调用者必须把空当本次异常。
            return Optional.empty();
        } finally {
            if (bytes != null) Arrays.fill(bytes, (byte) 0);
        }
    }

    private Bindings bindings() {
        return new Bindings(binding(HostRole.BACKUP), binding(HostRole.DMZ));
    }

    private RawBinding binding(HostRole role) {
        String prefix = "eam.deployment.host-monitor." + role.name().toLowerCase(Locale.ROOT) + ".";
        return new RawBinding(
                environment.getProperty(prefix + "uri"),
                environment.getProperty(prefix + "ssl-bundle"),
                environment.getProperty(prefix + "peer-certificate-sha256"));
    }

    private Policies policies() {
        return new Policies(
                parameters.requiredValue("ops.time.warn-skew-seconds"),
                parameters.requiredValue("ops.time.max-age-seconds"),
                parameters.requiredValue("ops.host.max-age-seconds"),
                parameters.requiredValue("ops.host.disk.warn-percent"));
    }

    private static BigDecimal positiveDecimal(String value) {
        if (value == null || !value.matches("(?:0|[1-9][0-9]{0,27})(?:\\.[0-9]{1,28})?"))
            throw new IllegalArgumentException();
        BigDecimal decimal = new BigDecimal(value);
        BigDecimal canonical = decimal.stripTrailingZeros();
        // hardcode-ok: Q-381/Q-416：28位精度是与Windows decimal兼容的解析预算。
        if (decimal.signum() <= 0
                || canonical.precision() > PROTOCOL_DECIMAL_DIGITS
                // hardcode-ok: Q-381/Q-416：正负28 scale为decimal解析预算，数值来自ParamApi。
                || canonical.scale() < -28
                || canonical.scale() > PROTOCOL_DECIMAL_DIGITS
                || decimal.compareTo(MAX_DECIMAL) > 0) throw new IllegalArgumentException();
        return decimal;
    }

    private static int positiveInteger(String value, int maximum) {
        if (value == null || !value.matches("[1-9][0-9]{0,4}"))
            throw new IllegalArgumentException();
        int number = Integer.parseInt(value);
        if (number > maximum) throw new IllegalArgumentException();
        return number;
    }

    private record RawBinding(String uri, String sslBundle, String peerCertificateSha256) {}

    private record Bindings(RawBinding backup, RawBinding dmz) {}

    private record Policies(
            String timeThreshold, String timeSampleAge, String statusAge, String diskThreshold) {}
}
