package com.plant.eam.imports.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum ImportErrors implements ErrorCode {
    WORKBOOK_INVALID("IMP-001", "工作簿格式不符合导入定义", HttpStatus.UNPROCESSABLE_ENTITY),
    NOT_FOUND("IMP-002", "导入任务或定义不存在", HttpStatus.NOT_FOUND),
    STATE_CONFLICT("IMP-003", "导入任务状态不允许此动作", HttpStatus.CONFLICT),
    PERMISSION_DENIED("IMP-004", "没有该导入定义的操作权限", HttpStatus.FORBIDDEN),
    ATTACHMENT_INVALID("IMP-005", "导入附件缺失或文件名不唯一", HttpStatus.UNPROCESSABLE_ENTITY);
    private final String code;
    private final String message;
    private final HttpStatus status;

    ImportErrors(String code, String message, HttpStatus status) {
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
