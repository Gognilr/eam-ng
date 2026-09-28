package com.plant.eam.common.config.crypto;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class MasterKeyLoader {

    private MasterKeyLoader() {}

    public static byte[] load(Path path) {
        final byte[] key;
        try {
            key = Files.readAllBytes(path);
        } catch (IOException exception) {
            throw new IllegalStateException("无法读取配置主密钥文件", exception);
        }
        if (key.length != ConfigSecretCipher.MASTER_KEY_BYTES) {
            throw new IllegalStateException("配置主密钥文件必须恰好包含 32 字节");
        }
        return key;
    }
}
