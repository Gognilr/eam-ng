package com.plant.eam.authz.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum AuthzErrors implements ErrorCode {
    UNKNOWN_ORGANIZATION_SCOPE("AUTHZ-001", "数据范围规则包含未知组织范围", HttpStatus.INTERNAL_SERVER_ERROR),
    UNKNOWN_SPECIALTY_SCOPE("AUTHZ-002", "数据范围规则包含未知专业范围", HttpStatus.INTERNAL_SERVER_ERROR),
    UNKNOWN_DOMAIN_SCOPE("AUTHZ-003", "数据范围规则包含未知资产域范围", HttpStatus.INTERNAL_SERVER_ERROR),
    STALE_VERSION("AUTHZ-004", "记录已被其他操作更新，请刷新后重试", HttpStatus.CONFLICT),
    BUILTIN_ROLE_IMMUTABLE("AUTHZ-005", "内置角色不能停用或修改编码", HttpStatus.CONFLICT),
    ROLE_NOT_FOUND("AUTHZ-006", "角色不存在", HttpStatus.NOT_FOUND),
    SCOPE_RULE_NOT_FOUND("AUTHZ-007", "数据范围规则不存在", HttpStatus.NOT_FOUND),
    INVALID_ROLE_COMMAND("AUTHZ-008", "角色或数据范围参数无效", HttpStatus.UNPROCESSABLE_ENTITY),
    PERMISSION_NOT_FOUND("AUTHZ-009", "权限点不存在或已废弃", HttpStatus.UNPROCESSABLE_ENTITY),
    USER_ROLE_NOT_FOUND("AUTHZ-010", "用户例外授权不存在", HttpStatus.NOT_FOUND),
    BUILTIN_ROLE_DELETE_DENIED("AUTHZ-011", "内置角色不能停用", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus status;

    AuthzErrors(String code, String message, HttpStatus status) {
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
