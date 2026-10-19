package com.plant.eam.file.app;

import com.plant.eam.config.spi.ConfigPackageStorage;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** 配置包文件通过 file 模块既有分类、扫描和卷存储流程持久化。 */
@Component
class ConfigPackageStorageAdapter implements ConfigPackageStorage {

    private final FileService fileService;

    ConfigPackageStorageAdapter(FileService fileService) {
        this.fileService = fileService;
    }

    @Override
    public UUID store(byte[] content, String fileName) {
        return fileService.storeConfigPackage(content, fileName);
    }

    @Override
    public byte[] read(UUID fileId) {
        return fileService.readConfigPackage(fileId);
    }
}
