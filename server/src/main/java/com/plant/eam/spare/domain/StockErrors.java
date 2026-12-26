package com.plant.eam.spare.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum StockErrors implements ErrorCode {
    INSUFFICIENT("SPARE-003", "机旁库存不足，请先核对盘点结果");
    private final String code, message;

    StockErrors(String code, String message) {
        this.code = code;
        this.message = message;
    }

    public String code() {
        return code;
    }

    public String message() {
        return message;
    }

    public HttpStatus status() {
        return HttpStatus.CONFLICT;
    }
}
