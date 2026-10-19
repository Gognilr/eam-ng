package com.plant.eam.iam.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum IamErrors implements ErrorCode {
    PASSWORD_TOO_SHORT("IAM-001", "新口令长度不符合当前策略", HttpStatus.UNPROCESSABLE_ENTITY),
    PASSWORD_COMPLEXITY("IAM-002", "新口令复杂度不符合当前策略", HttpStatus.UNPROCESSABLE_ENTITY),
    CURRENT_PASSWORD_INVALID("IAM-003", "当前口令不正确", HttpStatus.UNPROCESSABLE_ENTITY),
    PASSWORD_SAME_AS_CURRENT("IAM-004", "新口令不能与当前口令相同", HttpStatus.UNPROCESSABLE_ENTITY),
    PASSWORD_RECENTLY_USED("IAM-005", "新口令不能与近期使用过的口令相同", HttpStatus.UNPROCESSABLE_ENTITY),
    ACCOUNT_NOT_LOCKED("IAM-006", "账号当前未锁定，不能执行解锁", HttpStatus.CONFLICT),
    DEVICE_TRUST_REJECTED("IAM-007", "移动终端请求未经过受信入口", HttpStatus.FORBIDDEN),
    DEVICE_CERT_INVALID("IAM-008", "移动终端证书无效", HttpStatus.UNAUTHORIZED),
    DEVICE_DISABLED("IAM-009", "移动终端已停用", HttpStatus.FORBIDDEN),
    DEVICE_WIPE_PENDING("IAM-010", "移动终端待清除本地数据", HttpStatus.FORBIDDEN),
    ENROLLMENT_CODE_INVALID("IAM-011", "终端注册码无效、过期或已使用", HttpStatus.UNPROCESSABLE_ENTITY),
    CA_UNAVAILABLE("IAM-012", "未配置唯一有效的设备证书签发 CA", HttpStatus.SERVICE_UNAVAILABLE),
    QUICK_LOGIN_REJECTED("IAM-013", "身份复核失败", HttpStatus.UNAUTHORIZED),
    APP_TOKEN_INVALID("IAM-014", "App 令牌无效或已失效", HttpStatus.UNAUTHORIZED),
    DEVICE_STATE_CONFLICT("IAM-015", "当前终端状态不允许此操作", HttpStatus.CONFLICT),
    DEVICE_CSR_INVALID("IAM-016", "终端证书请求无效", HttpStatus.UNPROCESSABLE_ENTITY),
    QR_CARD_RENDERER_UNAVAILABLE("IAM-017", "个人二维码卡片渲染不可用", HttpStatus.SERVICE_UNAVAILABLE),
    BOOTSTRAP_UNAVAILABLE("IAM-018", "可信本机管理员初始化条件未满足", HttpStatus.SERVICE_UNAVAILABLE),
    BOOTSTRAP_ALREADY_CLOSED("IAM-019", "首次管理员初始化入口已关闭", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus status;

    IamErrors(String code, String message, HttpStatus status) {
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
