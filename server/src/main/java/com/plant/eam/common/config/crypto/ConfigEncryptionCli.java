package com.plant.eam.common.config.crypto;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/** 安装器通过标准输入传入口令，直接写入受保护的临时密文文件；不启动 Spring。 */
public final class ConfigEncryptionCli {
    private ConfigEncryptionCli() {}

    public static void main(String[] args) {
        byte[] key = null;
        byte[] input = null;
        byte[] encryptedBytes = null;
        boolean failed = false;
        try {
            // hardcode-ok: Q-416：CLI协议恰好密钥路径与输出路径两个参数。
            if (args.length != 2) throw new IllegalArgumentException("加密参数无效");
            Path keyPath = Path.of(args[0]);
            Path output = Path.of(args[1]);
            if (!keyPath.isAbsolute()
                    || !output.isAbsolute()
                    || Files.isSymbolicLink(keyPath)
                    || Files.exists(output)) {
                throw new IllegalArgumentException("加密文件路径无效");
            }
            key = MasterKeyLoader.load(keyPath);
            input = System.in.readNBytes(16385);
            // hardcode-ok: Q-416：16KiB stdin读取预算，不复制业务参数默认值。
            if (input.length == 0 || input.length > 16384) {
                throw new IllegalArgumentException("输入长度无效");
            }
            // 规格：08 / Q-393；非法UTF8不能通过替换字符改变待加密口令。
            var plaintext =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(input))
                            .toString();
            var encrypted = ConfigSecretCipher.encrypt(plaintext, key);
            encryptedBytes = encrypted.getBytes(StandardCharsets.UTF_8);
            // hardcode-ok: 64KiB是安装密文文件技术预算，不是业务策略。
            if (encryptedBytes.length == 0 || encryptedBytes.length > 65536) {
                throw new IllegalArgumentException("密文长度无效");
            }
            try (var channel =
                    FileChannel.open(
                            output, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                var bytes = ByteBuffer.wrap(encryptedBytes);
                while (bytes.hasRemaining()) channel.write(bytes);
                channel.force(true);
            }
        } catch (Exception exception) {
            System.err.println("安装配置加密失败");
            failed = true;
        } finally {
            if (encryptedBytes != null) Arrays.fill(encryptedBytes, (byte) 0);
            if (input != null) Arrays.fill(input, (byte) 0);
            if (key != null) Arrays.fill(key, (byte) 0);
        }
        if (failed) System.exit(1);
    }
}
