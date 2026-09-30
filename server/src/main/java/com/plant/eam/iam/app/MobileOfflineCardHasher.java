package com.plant.eam.iam.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;

/** Implements the offline IC card digest contract from P1 3.4 and Q-220. */
final class MobileOfflineCardHasher {

    private static final int SALT_BYTES = 16;

    private MobileOfflineCardHasher() {}

    static String newSalt(SecureRandom random) {
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        return HexFormat.of().formatHex(salt);
    }

    static String canonicalUid(String uid) {
        if (uid == null || uid.isBlank()) throw new IllegalArgumentException("IC 卡 UID 不能为空");
        return uid.strip().toUpperCase(Locale.ROOT);
    }

    static String sha256(String uid, String saltHex) {
        if (saltHex == null || !saltHex.matches("[0-9a-f]{32}")) {
            throw new IllegalArgumentException("IC 卡离线盐格式无效");
        }
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(
                                            (canonicalUid(uid) + saltHex)
                                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK 缺少 SHA-256", exception);
        }
    }
}
