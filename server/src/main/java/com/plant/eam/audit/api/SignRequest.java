package com.plant.eam.audit.api;

import java.util.UUID;

/**
 * 临时身份凭据仅用于当次校验，不得存库或记录日志。PIN 使用 PIN 原文；QR_PIN 和 CARD_PIN 使用仅含 credential、pin 两个字符串字段的紧凑 JSON 载荷。
 */
public record SignRequest(
        String docType,
        UUID docId,
        String purpose,
        String authMethod,
        String credential,
        String passProof,
        UUID imageFileId,
        UUID inkDataFileId,
        boolean useSample) {
    @Override
    public String toString() {
        return "SignRequest[身份凭据已隐藏]";
    }
}
