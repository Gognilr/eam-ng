package com.plant.eam.common.config.crypto;

import com.plant.eam.common.api.FileContentApi;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Encrypts stored file content with the versioned format defined by P3 section 3.1. */
@Component
final class FileContentCipher implements FileContentApi {

    private static final byte[] HEADER = {'E', 'A', 'M', 'F', 1};
    private static final byte[] HKDF_SALT =
            "eam:file-content:salt:v1".getBytes(StandardCharsets.UTF_8);
    private static final byte[] HKDF_INFO =
            "eam:file-content:key:v1".getBytes(StandardCharsets.UTF_8);
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int TAG_BYTES = TAG_BITS / Byte.SIZE;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path masterKeyPath;
    private volatile byte[] cachedFileKey;

    FileContentCipher(
            @Value("${eam.security.master-key-file:C:/EAM/config/master.key}")
                    String masterKeyPath) {
        this.masterKeyPath = Path.of(masterKeyPath);
    }

    @Override
    public byte[] encrypt(byte[] plaintext) {
        Objects.requireNonNull(plaintext, "plaintext");
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(fileKey(), "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(HEADER);
            byte[] ciphertext = cipher.doFinal(plaintext);
            byte[] envelope = new byte[HEADER.length + nonce.length + ciphertext.length];
            System.arraycopy(HEADER, 0, envelope, 0, HEADER.length);
            System.arraycopy(nonce, 0, envelope, HEADER.length, nonce.length);
            System.arraycopy(
                    ciphertext, 0, envelope, HEADER.length + nonce.length, ciphertext.length);
            return envelope;
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("文件内容加密失败", exception);
        }
    }

    @Override
    public byte[] decrypt(byte[] envelope) {
        Objects.requireNonNull(envelope, "envelope");
        int payloadOffset = HEADER.length + NONCE_BYTES;
        if (envelope.length < payloadOffset + TAG_BYTES
                || !Arrays.equals(HEADER, Arrays.copyOf(envelope, HEADER.length))) {
            throw new IllegalStateException("文件密文格式无效");
        }
        byte[] nonce = Arrays.copyOfRange(envelope, HEADER.length, payloadOffset);
        byte[] ciphertext = Arrays.copyOfRange(envelope, payloadOffset, envelope.length);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(fileKey(), "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(HEADER);
            return cipher.doFinal(ciphertext);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("文件密文认证失败", exception);
        }
    }

    private byte[] fileKey() {
        byte[] key = cachedFileKey;
        if (key == null) {
            synchronized (this) {
                key = cachedFileKey;
                if (key == null) {
                    key = deriveFileKey();
                    cachedFileKey = key;
                }
            }
        }
        return key.clone();
    }

    private byte[] deriveFileKey() {
        byte[] masterKey = MasterKeyLoader.load(masterKeyPath);
        byte[] pseudorandomKey = null;
        try {
            Mac extract = Mac.getInstance("HmacSHA256");
            extract.init(new SecretKeySpec(HKDF_SALT, "HmacSHA256"));
            pseudorandomKey = extract.doFinal(masterKey);

            Mac expand = Mac.getInstance("HmacSHA256");
            expand.init(new SecretKeySpec(pseudorandomKey, "HmacSHA256"));
            expand.update(HKDF_INFO);
            expand.update((byte) 1);
            return expand.doFinal();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("文件密钥派生失败", exception);
        } finally {
            Arrays.fill(masterKey, (byte) 0);
            if (pseudorandomKey != null) {
                Arrays.fill(pseudorandomKey, (byte) 0);
            }
        }
    }
}
