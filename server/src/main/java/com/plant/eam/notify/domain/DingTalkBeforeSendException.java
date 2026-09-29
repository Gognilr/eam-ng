package com.plant.eam.notify.domain;

/** 获取凭据失败时尚未调用发送接口，可以按发件箱机制安全重试。 */
public class DingTalkBeforeSendException extends RuntimeException {
    public DingTalkBeforeSendException() {
        super("钉钉认证尚未完成，未执行发送");
    }
}
