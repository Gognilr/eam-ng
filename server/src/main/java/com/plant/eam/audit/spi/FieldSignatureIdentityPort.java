package com.plant.eam.audit.spi;

import java.util.UUID;

/** 准入证提供方验证有效本人准入证及照片核对证明，缺失时拒绝。 */
public interface FieldSignatureIdentityPort {
    Person verifyPass(String proof);

    record Person(UUID id, String name) {}
}
