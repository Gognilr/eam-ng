package com.plant.eam.search.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum SearchErrors implements ErrorCode {
    SOURCE_UNAVAILABLE("SEARCH-001", "检索来源不存在或未提供权限能力", HttpStatus.NOT_FOUND),
    INVALID_DOCUMENT("SEARCH-002", "检索文档或查询格式无效", HttpStatus.UNPROCESSABLE_ENTITY),
    PERMISSION_DENIED("SEARCH-003", "没有检索索引维护权限", HttpStatus.FORBIDDEN),
    EXTRACTION_FAILED("SEARCH-004", "附件正文无法安全提取", HttpStatus.UNPROCESSABLE_ENTITY),
    MAINTENANCE_LOCKED("SEARCH-005", "系统维护期间不能开始检索后台写入", HttpStatus.SERVICE_UNAVAILABLE);
    private final String code;
    private final String message;
    private final HttpStatus status;

    SearchErrors(String code, String message, HttpStatus status) {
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
