package com.plant.eam.attr.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum AttrErrors implements ErrorCode {
    TEMPLATE_NOT_FOUND("ATTR-001", "属性模板不存在", HttpStatus.NOT_FOUND),
    VERSION_NOT_FOUND("ATTR-002", "属性模板版本不存在", HttpStatus.NOT_FOUND),
    MIGRATION_NOT_FOUND("ATTR-003", "属性迁移任务不存在", HttpStatus.NOT_FOUND),
    DEFINITION_INVALID("ATTR-004", "属性模板定义无效：{0}", HttpStatus.UNPROCESSABLE_ENTITY),
    TEMPLATE_STATE_CONFLICT("ATTR-005", "属性模板版本状态或版本号已变化", HttpStatus.CONFLICT),
    MIGRATION_PROVIDER_UNAVAILABLE("ATTR-006", "目标数据模块未提供迁移能力", HttpStatus.CONFLICT),
    MIGRATION_MAPPING_INVALID("ATTR-007", "属性迁移映射无效：{0}", HttpStatus.UNPROCESSABLE_ENTITY),
    MIGRATION_STATE_CONFLICT("ATTR-008", "属性迁移任务当前状态不允许此操作", HttpStatus.CONFLICT),
    TEMPLATE_CONFLICT("ATTR-009", "属性模板编码或目标绑定已存在", HttpStatus.CONFLICT),
    MAINTENANCE_LOCKED("ATTR-010", "系统维护期间不能开始属性迁移", HttpStatus.SERVICE_UNAVAILABLE);

    private final String code;
    private final String message;
    private final HttpStatus status;

    AttrErrors(String code, String message, HttpStatus status) {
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
