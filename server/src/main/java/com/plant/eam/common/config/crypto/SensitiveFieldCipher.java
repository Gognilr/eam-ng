package com.plant.eam.common.config.crypto;

import com.plant.eam.common.api.SensitiveFieldApi;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Protects sensitive fields using the storage format defined in 03 section 11. */
@Component
public final class SensitiveFieldCipher implements SensitiveFieldApi {

    private static final String VERSION = "v1:";
    private static final String HASH_CONTEXT = "eam:field-hmac:v1:org-person.mobile";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int TAG_BYTES = TAG_BITS / Byte.SIZE;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path masterKeyPath;
    private volatile byte[] cachedMasterKey;

    public SensitiveFieldCipher(
            @Value("${eam.security.master-key-file:C:/EAM/config/master.key}")
                    String masterKeyPath) {
        this.masterKeyPath = Path.of(masterKeyPath);
    }

    @Override
    public SensitiveFieldApi.ProtectedValue protect(String plaintext) {
        Objects.requireNonNull(plaintext, "plaintext");
        String normalized = plaintext.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("敏感字段不能为空");
        }
        return new SensitiveFieldApi.ProtectedValue(
                encrypt(normalized), hmacHex(normalized), mask(normalized));
    }

    public String encrypt(String plaintext) {
        Objects.requireNonNull(plaintext, "plaintext");
        byte[] iv = new byte[IV_BYTES];
        RANDOM.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(masterKey(), "AES"),
                    new GCMParameterSpec(TAG_BITS, iv));
            byte[] ciphertextAndTag = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] payload = new byte[iv.length + ciphertextAndTag.length];
            System.arraycopy(iv, 0, payload, 0, iv.length);
            System.arraycopy(ciphertextAndTag, 0, payload, iv.length, ciphertextAndTag.length);
            return VERSION + Base64.getEncoder().encodeToString(payload);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("敏感字段加密失败", exception);
        }
    }

    @Override
    public String decrypt(String envelope) {
        Objects.requireNonNull(envelope, "envelope");
        if (!envelope.startsWith(VERSION)) {
            throw new IllegalArgumentException("敏感字段密文版本不受支持");
        }
        final byte[] payload;
        try {
            payload = Base64.getDecoder().decode(envelope.substring(VERSION.length()));
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("敏感字段密文编码无效", exception);
        }
        if (payload.length < IV_BYTES + TAG_BYTES) {
            throw new IllegalArgumentException("敏感字段密文长度无效");
        }
        byte[] iv = Arrays.copyOfRange(payload, 0, IV_BYTES);
        byte[] ciphertextAndTag = Arrays.copyOfRange(payload, IV_BYTES, payload.length);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(masterKey(), "AES"),
                    new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(ciphertextAndTag), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("敏感字段密文认证失败", exception);
        }
    }

    public String hmacHex(String value) {
        Objects.requireNonNull(value, "value");
        try {
            Mac derivation = Mac.getInstance("HmacSHA256");
            derivation.init(new SecretKeySpec(masterKey(), "HmacSHA256"));
            byte[] derivedKey = derivation.doFinal(HASH_CONTEXT.getBytes(StandardCharsets.UTF_8));
            Mac hmac = Mac.getInstance("HmacSHA256");
            hmac.init(new SecretKeySpec(derivedKey, "HmacSHA256"));
            return HexFormat.of().formatHex(hmac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("敏感字段索引计算失败", exception);
        }
    }

    @Override
    public String mask(String value) {
        Objects.requireNonNull(value, "value");
        int visible = Math.min(4, value.length());
        if (value.length() <= visible) {
            return "*".repeat(value.length());
        }
        return "*".repeat(value.length() - visible) + value.substring(value.length() - visible);
    }

    private byte[] masterKey() {
        byte[] key = cachedMasterKey;
        if (key == null) {
            synchronized (this) {
                key = cachedMasterKey;
                if (key == null) {
                    key = MasterKeyLoader.load(masterKeyPath);
                    cachedMasterKey = key;
                }
            }
        }
        return key.clone();
    }
}
