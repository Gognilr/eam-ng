package com.plant.eam.sync.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum SyncErrors implements ErrorCode {
    OFFLINE_IDENTITY_UNPROVEN("SYNC-001", "离线操作缺少可验证的用户绑定证明", HttpStatus.UNPROCESSABLE_ENTITY),
    DATASET_PROVIDER_UNAVAILABLE("SYNC-002", "同步数据集缺少唯一可用的真实提供方", HttpStatus.SERVICE_UNAVAILABLE),
    OPERATION_HANDLER_UNAVAILABLE("SYNC-003", "同步操作缺少唯一可用的真实业务处理方", HttpStatus.SERVICE_UNAVAILABLE),
    DEVICE_SCOPE_UNAVAILABLE("SYNC-004", "无法验证终端或对象的数据范围", HttpStatus.SERVICE_UNAVAILABLE),
    OPERATION_ID_REUSED("SYNC-005", "同步操作编号已用于不同的终端或请求内容", HttpStatus.CONFLICT),
    APP_VERSION_UNSUPPORTED("SYNC-006", "当前 App 版本低于最低可用版本", HttpStatus.UPGRADE_REQUIRED),
    APP_VERSION_INVALID("SYNC-007", "App 版本格式无效", HttpStatus.UNPROCESSABLE_ENTITY);

    private final String code;
    private final String message;
    private final HttpStatus status;

    SyncErrors(String code, String message, HttpStatus status) {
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
