package com.plant.eam.config.spi;

import java.util.UUID;

/** 配置包文件存取端口，由 file 模块实现。 */
public interface ConfigPackageStorage {
    UUID store(byte[] content, String fileName);

    byte[] read(UUID fileId);
}
