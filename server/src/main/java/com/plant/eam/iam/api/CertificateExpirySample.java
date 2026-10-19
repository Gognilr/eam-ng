package com.plant.eam.iam.api;

import java.time.OffsetDateTime;

/** AVAILABLE包含实际有效期（允许已过期）；UNAVAILABLE的有效期为空，不包含证书或标识。 */
public record CertificateExpirySample(
        String state,
        OffsetDateTime notBefore,
        OffsetDateTime notAfter,
        OffsetDateTime observedAt) {}
