package com.plant.eam.common.config.crypto;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class MasterKeyLoader {

    private MasterKeyLoader() {}

    public static byte[] load(Path path) {
        byte[] key = null;
        // 规格：08 / Q-392；多读一字节证明超长，不整体缓存未知材料。
        try (var input = Files.newInputStream(path)) {
            key = input.readNBytes(ConfigSecretCipher.MASTER_KEY_BYTES + 1);
        } catch (IOException exception) {
            if (key != null) Arrays.fill(key, (byte) 0);
            throw new IllegalStateException("无法读取配置主密钥文件");
        }
        if (key.length != ConfigSecretCipher.MASTER_KEY_BYTES) {
            Arrays.fill(key, (byte) 0);
            throw new IllegalStateException("配置主密钥文件必须恰好包含 32 字节");
        }
        return key;
    }
}
