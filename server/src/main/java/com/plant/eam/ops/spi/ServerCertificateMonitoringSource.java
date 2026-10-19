package com.plant.eam.ops.spi;

import com.plant.eam.iam.api.CertificateExpirySample;
import java.util.Map;

/** 实际服务器公有证书的有效期来源；缺材料须返回不可用，不接受客户端材料。 */
public interface ServerCertificateMonitoringSource {
    /** 固定返回APP_HTTPS、INTERNAL_PROXY、DMZ_PROXY三个来源，不包含路径或证书正文。 */
    Map<String, CertificateExpirySample> samples();
}
