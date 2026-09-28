package com.plant.eam.config.spi;

/** 配置包扩展点用于标识导入内容无效。 */
public final class ConfigPackageInvalidException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ConfigPackageInvalidException(String message) {
        super(message);
    }
}
