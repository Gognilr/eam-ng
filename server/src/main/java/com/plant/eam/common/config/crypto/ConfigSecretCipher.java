package com.plant.eam.common.config.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Encrypts configuration secrets using the ENC(v1:...) format defined in 08. */
public final class ConfigSecretCipher {

    private static final String PREFIX = "ENC(";
    private static final String VERSION = "v1:";
    static final int MASTER_KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int TAG_BYTES = TAG_BITS / Byte.SIZE;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private ConfigSecretCipher() {}

    public static String encrypt(String plaintext, byte[] masterKey) {
        Objects.requireNonNull(plaintext, "plaintext");
        validateMasterKey(masterKey);

        byte[] iv = new byte[IV_BYTES];
        SECURE_RANDOM.nextBytes(iv);
        byte[] keyCopy = null;
        byte[] plaintextBytes = null;
        byte[] ciphertextAndTag = null;
        byte[] payload = null;
        try {
            keyCopy = masterKey.clone();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(keyCopy, "AES"),
                    new GCMParameterSpec(TAG_BITS, iv));
            plaintextBytes = plaintext.getBytes(StandardCharsets.UTF_8);
            ciphertextAndTag = cipher.doFinal(plaintextBytes);
            payload = new byte[iv.length + ciphertextAndTag.length];
            System.arraycopy(iv, 0, payload, 0, iv.length);
            System.arraycopy(ciphertextAndTag, 0, payload, iv.length, ciphertextAndTag.length);
            return PREFIX + VERSION + Base64.getEncoder().encodeToString(payload) + ")";
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("配置加密失败", exception);
        } finally {
            clear(keyCopy, plaintextBytes, iv, ciphertextAndTag, payload);
        }
    }

    public static String decrypt(String envelope, byte[] masterKey) {
        Objects.requireNonNull(envelope, "envelope");
        validateMasterKey(masterKey);
        if (!envelope.startsWith(PREFIX) || !envelope.endsWith(")")) {
            throw new IllegalArgumentException("配置密文格式无效");
        }

        String payloadText = envelope.substring(PREFIX.length(), envelope.length() - 1);
        if (!payloadText.startsWith(VERSION)) {
            throw new IllegalArgumentException("配置密文版本不受支持");
        }

        final byte[] payload;
        try {
            payload = Base64.getDecoder().decode(payloadText.substring(VERSION.length()));
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("配置密文编码无效", exception);
        }
        if (payload.length < IV_BYTES + TAG_BYTES) {
            Arrays.fill(payload, (byte) 0);
            throw new IllegalArgumentException("配置密文长度无效");
        }

        byte[] iv = null;
        byte[] ciphertextAndTag = null;
        byte[] keyCopy = null;
        byte[] plaintextBytes = null;
        try {
            iv = Arrays.copyOfRange(payload, 0, IV_BYTES);
            ciphertextAndTag = Arrays.copyOfRange(payload, IV_BYTES, payload.length);
            keyCopy = masterKey.clone();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(keyCopy, "AES"),
                    new GCMParameterSpec(TAG_BITS, iv));
            plaintextBytes = cipher.doFinal(ciphertextAndTag);
            return new String(plaintextBytes, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("配置密文认证失败", exception);
        } finally {
            clear(keyCopy, plaintextBytes, iv, ciphertextAndTag, payload);
        }
    }

    // 规格：08 / Q-394；只清本次局部数组，不改变调用者借用的密钥。
    private static void clear(byte[]... buffers) {
        for (byte[] buffer : buffers) {
            if (buffer != null) Arrays.fill(buffer, (byte) 0);
        }
    }

    private static void validateMasterKey(byte[] masterKey) {
        Objects.requireNonNull(masterKey, "masterKey");
        if (masterKey.length != MASTER_KEY_BYTES) {
            throw new IllegalArgumentException("主密钥必须为 32 字节");
        }
    }
}
