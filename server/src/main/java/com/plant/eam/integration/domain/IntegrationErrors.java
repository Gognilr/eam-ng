package com.plant.eam.integration.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum IntegrationErrors implements ErrorCode {
    CONFIGURATION_NOT_FOUND("ITG-001", "集成配置不存在", HttpStatus.NOT_FOUND),
    CONFIGURATION_INVALID("ITG-002", "集成配置无效", HttpStatus.BAD_REQUEST),
    OUTBOX_MESSAGE_NOT_FOUND("ITG-003", "发件箱消息不存在", HttpStatus.NOT_FOUND),
    OUTBOX_STATE_CONFLICT("ITG-004", "发件箱消息状态已变化", HttpStatus.CONFLICT),
    CONNECTION_TESTER_UNAVAILABLE("ITG-005", "当前集成未提供连接测试能力", HttpStatus.SERVICE_UNAVAILABLE),
    INBOUND_VERIFIER_UNAVAILABLE("ITG-006", "当前集成未提供入站请求验证能力", HttpStatus.UNAUTHORIZED),
    INBOUND_HANDLER_UNAVAILABLE("ITG-007", "当前集成未提供入站消息处理能力", HttpStatus.NOT_FOUND),
    INTEGRATION_ADAPTER_UNAVAILABLE("ITG-008", "当前集成未提供消息处理能力", HttpStatus.SERVICE_UNAVAILABLE),
    RECON_RUN_NOT_FOUND("ITG-009", "集成对账记录不存在", HttpStatus.NOT_FOUND),
    RECON_RUN_STATE_CONFLICT("ITG-010", "集成对账记录状态已变化", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus status;

    IntegrationErrors(String code, String message, HttpStatus status) {
        this.code = code;
        this.message = message;
        this.status = status;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String message() {
        return message;
    }

    @Override
    public HttpStatus status() {
        return status;
    }
}
