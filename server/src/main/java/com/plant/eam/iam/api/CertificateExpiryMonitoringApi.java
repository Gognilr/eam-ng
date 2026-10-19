package com.plant.eam.iam.api;

/** IAM拥有的中间CA到期采样；不向运维提供签发材料或签发能力。 */
public interface CertificateExpiryMonitoringApi {
    /** 返回本次活动中间CA的公有有效期；不可用时不返回旧有效期。 */
    CertificateExpirySample activeIntermediate();
}
