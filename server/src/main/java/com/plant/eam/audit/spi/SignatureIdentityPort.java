package com.plant.eam.audit.spi;

import java.util.UUID;

/** IAM 提供当前登录人及口令再认证，拒绝客户端自报身份。 */
public interface SignatureIdentityPort {
    Actor current();

    boolean verifyPassword(String credential);

    record Actor(UUID userId, UUID personId, String name) {}
}
