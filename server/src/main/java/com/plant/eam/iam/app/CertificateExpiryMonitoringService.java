package com.plant.eam.iam.app;

import com.plant.eam.iam.api.CertificateExpiryMonitoringApi;
import com.plant.eam.iam.api.CertificateExpirySample;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CertificateExpiryMonitoringService implements CertificateExpiryMonitoringApi {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_KEY_CERT_SIGN_BIT = 5;

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public CertificateExpiryMonitoringService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public CertificateExpirySample activeIntermediate() {
        // 规格：08第7节、P1 3.4 / Q-327；不查询key_enc或chain_pem，不解密、不联网。
        // hardcode-ok: 64KiB公有证书解析预算、2行歧义检测为技术边界，不是业务策略。
        var candidates =
                jdbc.query(
                        "select case when octet_length(cert_pem)<=65536 then cert_pem end as cert_pem, not_after from sys.iam_ca where status='ACTIVE' limit 2",
                        (rs, row) ->
                                new PublicCa(
                                        rs.getString("cert_pem"),
                                        rs.getObject("not_after", OffsetDateTime.class)));
        var observedAt = OffsetDateTime.now(clock);
        if (candidates.size() != 1) return unavailable(observedAt);
        var ca = candidates.getFirst();
        if (ca.pem() == null || ca.pem().isBlank() || ca.notAfter() == null)
            return unavailable(observedAt);
        try {
            var certificate = DeviceCertificateAuthority.parseCertificate(ca.pem());
            var before = certificate.getNotBefore().toInstant();
            var after = certificate.getNotAfter().toInstant();
            boolean[] usage = certificate.getKeyUsage();
            // hardcode-ok: X.509 KeyUsage的KeyCertSign位为5，属于协议骨架。
            if (certificate.getBasicConstraints() < 0
                    || usage == null
                    || usage.length <= PROTOCOL_KEY_CERT_SIGN_BIT
                    || !usage[5]
                    || !before.isBefore(after)
                    || before.isAfter(observedAt.toInstant())
                    || !after.equals(ca.notAfter().toInstant())) {
                return unavailable(observedAt);
            }
            // 已过期也是可信日期采样，留给ops配置化告警判断；不调用checkValidity吞掉日期。
            return new CertificateExpirySample(
                    "AVAILABLE",
                    OffsetDateTime.ofInstant(before, ZoneOffset.UTC),
                    OffsetDateTime.ofInstant(after, ZoneOffset.UTC),
                    observedAt);
        } catch (RuntimeException exception) {
            // 只处理公有解析错误；数据库错误在此范围外向上传播，不输出材料或原异常。
            return unavailable(observedAt);
        }
    }

    private CertificateExpirySample unavailable(OffsetDateTime observedAt) {
        return new CertificateExpirySample("UNAVAILABLE", null, null, observedAt);
    }

    private record PublicCa(String pem, OffsetDateTime notAfter) {}
}
