package com.plant.eam.audit.spi;

import java.util.UUID;

/** 后续终端模块验证 PIN/二维码/刷卡及终端证书，不使用客户端终端编号。 */
public interface SignatureTerminalPort {
    UUID verifyCurrentUser(String method, String credential, UUID userId);
}
