package com.plant.eam.common.api;

import com.plant.eam.common.ErrorCode;
import java.text.MessageFormat;
import org.springframework.http.HttpStatus;

/** Carries a stable business error across module APIs to the common HTTP advice. */
public final class BizException extends RuntimeException {

    private final ErrorCode errorCode;

    public BizException(ErrorCode errorCode, Object... arguments) {
        super(format(errorCode, arguments));
        this.errorCode = errorCode;
    }

    public String code() {
        return errorCode.responseCode();
    }

    public HttpStatus status() {
        return errorCode.status();
    }

    private static String format(ErrorCode errorCode, Object[] arguments) {
        if (arguments == null || arguments.length == 0) {
            return errorCode.message();
        }
        return MessageFormat.format(errorCode.message(), arguments);
    }
}
