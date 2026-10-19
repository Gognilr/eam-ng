package com.plant.eam.common.api;

/** A rate-limited request with the minimum retry delay required by HTTP 429. */
public final class TooManyRequestsException extends RuntimeException {

    private final long retryAfterSeconds;

    public TooManyRequestsException(long retryAfterSeconds) {
        super("登录请求过于频繁，请稍后重试");
        if (retryAfterSeconds < 1) {
            throw new IllegalArgumentException("Retry-After 必须至少为 1 秒");
        }
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
