package com.plant.eam.common;

import org.springframework.http.HttpStatus;

public interface ErrorCode {

    String code();

    /** 已发布的响应编码。默认与目录编号相同。 */
    default String responseCode() {
        return code();
    }

    String message();

    HttpStatus status();
}
