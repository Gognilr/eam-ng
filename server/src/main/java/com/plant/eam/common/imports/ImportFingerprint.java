package com.plant.eam.common.imports;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 以 UTF-8 字节长度分隔各字段，空串、缺值和业务文本中的分隔符不能互相冒充。 */
public final class ImportFingerprint {
    private ImportFingerprint() {}

    public static String of(String... components) {
        var digest = sha256();
        for (String part : components) {
            byte[] bytes = part == null ? null : part.getBytes(StandardCharsets.UTF_8);
            digest.update(
                    ByteBuffer.allocate(Integer.BYTES)
                            .putInt(bytes == null ? -1 : bytes.length)
                            .array());
            if (bytes != null) digest.update(bytes);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    public static String source(byte[] content) {
        return HexFormat.of().formatHex(sha256().digest(content));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
