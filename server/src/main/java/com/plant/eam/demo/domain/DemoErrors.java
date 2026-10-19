package com.plant.eam.demo.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum DemoErrors implements ErrorCode {
    APPROVER_UNAVAILABLE("DEMO-001", "审批人必须是已启用且拥有示例单据审批权限的用户", HttpStatus.UNPROCESSABLE_ENTITY),
    USER_ORGANIZATION_REQUIRED("DEMO-002", "当前用户没有有效组织归属", HttpStatus.UNPROCESSABLE_ENTITY),
    APPROVAL_FLOW_UNAVAILABLE("DEMO-003", "规则集没有返回可用审批流", HttpStatus.UNPROCESSABLE_ENTITY),
    ATTACHMENT_REQUIRES_DRAFT("DEMO-004", "只有草稿状态可以绑定附件", HttpStatus.CONFLICT),
    PINNED_RULE_VERSION_INVALID("DEMO-005", "单据锁定的规则版本无效", HttpStatus.INTERNAL_SERVER_ERROR),
    DOCUMENT_SERIALIZATION_FAILED("DEMO-006", "示例单据数据无法序列化", HttpStatus.INTERNAL_SERVER_ERROR);

    private final String code;
    private final String message;
    private final HttpStatus status;

    DemoErrors(String code, String message, HttpStatus status) {
        this.code = code;
        this.message = message;
        this.status = status;
    }

    public String code() {
        return code;
    }

    public String message() {
        return message;
    }

    public HttpStatus status() {
        return status;
    }
}
