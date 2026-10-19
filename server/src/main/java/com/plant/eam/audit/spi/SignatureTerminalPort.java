package com.plant.eam.audit.spi;

import java.util.UUID;

/** 由 IAM 实现的终端凭据复核端口。身份和返回的终端编号必须来自当前认证用户及可信终端上下文，不得信任 客户端自报身份或终端编号。 */
public interface SignatureTerminalPort {
    UUID verifyCurrentUser(String method, String credential, UUID userId);
}
