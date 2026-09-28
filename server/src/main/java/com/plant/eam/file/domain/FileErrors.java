package com.plant.eam.file.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum FileErrors implements ErrorCode {
    EMPTY_UPLOAD("FILE-001", "请选择要上传的文件", HttpStatus.BAD_REQUEST),
    FILE_TOO_LARGE("FILE-002", "文件大小超过当前分类限制", HttpStatus.PAYLOAD_TOO_LARGE),
    FILE_READ_FAILED("FILE-003", "读取上传文件失败", HttpStatus.BAD_REQUEST),
    MEDIA_TYPE_NOT_ALLOWED("FILE-004", "文件内容类型不在当前分类允许范围内", HttpStatus.UNSUPPORTED_MEDIA_TYPE),
    CATEGORY_MISMATCH("FILE-005", "附件分类与上传分类不一致", HttpStatus.UNPROCESSABLE_ENTITY),
    CONTENT_NOT_FOUND("FILE-006", "文件内容不存在", HttpStatus.NOT_FOUND),
    VIRUS_SCANNER_UNAVAILABLE("FILE-007", "当前环境未配置病毒扫描器", HttpStatus.SERVICE_UNAVAILABLE),
    FILE_SAVE_FAILED("FILE-008", "保存文件失败", HttpStatus.INTERNAL_SERVER_ERROR),
    CATEGORY_NOT_CONFIGURED("FILE-009", "文件分类未配置", HttpStatus.UNPROCESSABLE_ENTITY),
    STORAGE_PATH_INVALID("FILE-010", "文件卷路径不在当前存储根目录内", HttpStatus.INTERNAL_SERVER_ERROR),
    RELATIVE_PATH_INVALID("FILE-011", "文件路径无效", HttpStatus.BAD_REQUEST),
    IMAGE_PROCESSING_FAILED("FILE-012", "图片内容无法压缩处理", HttpStatus.UNPROCESSABLE_ENTITY),
    FILE_CONTENT_ENCRYPTION_FAILED("FILE-013", "文件内容加密失败", HttpStatus.INTERNAL_SERVER_ERROR),
    FILE_CONTENT_DECRYPTION_FAILED("FILE-014", "文件内容解密失败", HttpStatus.INTERNAL_SERVER_ERROR);

    private final String code;
    private final String message;
    private final HttpStatus status;

    FileErrors(String code, String message, HttpStatus status) {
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
