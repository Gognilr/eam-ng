package com.plant.eam.audit.api;

import java.util.UUID;

/** 业务模块在当前事务及签名动作权限校验后调用。 */
public interface SignatureApi {
    UUID sign(SignRequest request);

    SignatureStatus verify(UUID signatureId);
}
