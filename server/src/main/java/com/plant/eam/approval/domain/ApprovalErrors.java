package com.plant.eam.approval.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum ApprovalErrors implements ErrorCode {
    FLOW_UNAVAILABLE("APV-001", "审批流未发布或与单据类型不匹配", HttpStatus.UNPROCESSABLE_ENTITY),
    TASK_NOT_CREATED("APV-002", "审批流程未生成待办任务", HttpStatus.UNPROCESSABLE_ENTITY),
    APPROVER_STRATEGY_INVALID("APV-003", "审批人策略配置无效", HttpStatus.UNPROCESSABLE_ENTITY),
    APPROVER_UNAVAILABLE("APV-004", "未解析到可办理审批任务的人员", HttpStatus.UNPROCESSABLE_ENTITY),
    FLOW_VERSION_NOT_FOUND("APV-005", "审批流版本不存在", HttpStatus.NOT_FOUND),
    FLOW_DEFINITION_INVALID("APV-006", "审批流定义无效", HttpStatus.UNPROCESSABLE_ENTITY),
    FLOW_VERSION_CONFLICT("APV-007", "审批流版本已变化", HttpStatus.CONFLICT),
    TASK_ACTION_INVALID("APV-008", "当前审批任务不允许此操作", HttpStatus.CONFLICT),
    DELEGATION_CONFLICT("APV-009", "当前审批人存在重叠的有效委托", HttpStatus.CONFLICT),
    DELEGATION_INVALID("APV-010", "审批委托设置无效", HttpStatus.UNPROCESSABLE_ENTITY),
    SIGNATURE_CONFIRMATION_REQUIRED(
            "APV-011", "该审批节点要求再次验证当前账号口令", HttpStatus.UNPROCESSABLE_ENTITY),
    SIGNATURE_CONFIRMATION_FAILED("APV-012", "当前账号口令验证失败", HttpStatus.UNPROCESSABLE_ENTITY),
    ADMIN_REASSIGN_INVALID("APV-013", "管理员改派请求无效", HttpStatus.UNPROCESSABLE_ENTITY);

    private final String code;
    private final String message;
    private final HttpStatus status;

    ApprovalErrors(String code, String message, HttpStatus status) {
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
