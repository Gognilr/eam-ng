package com.plant.eam.common.config.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ConfigSecretCipherTest {

    private static final byte[] TEST_KEY = new byte[32];
    private static final int IV_BYTES = 12;

    @Test
    @DisplayName("AES-GCM 配置密文可往返且每次使用新的随机 IV")
    void encryptsAndDecryptsWithRandomIv() {
        String encrypted = ConfigSecretCipher.encrypt("test-only-value", TEST_KEY);
        String encryptedAgain = ConfigSecretCipher.encrypt("test-only-value", TEST_KEY);

        assertThat(encrypted).startsWith("ENC(v1:").endsWith(")");
        assertThat(encryptedAgain).isNotEqualTo(encrypted);
        assertThat(ConfigSecretCipher.decrypt(encrypted, TEST_KEY)).isEqualTo("test-only-value");
    }

    @Test
    @DisplayName("AES-GCM 修改密文后认证失败")
    void rejectsModifiedCiphertext() {
        String encrypted = ConfigSecretCipher.encrypt("test-only-value", TEST_KEY);
        String payloadText = encrypted.substring("ENC(v1:".length(), encrypted.length() - 1);
        byte[] payload = Base64.getDecoder().decode(payloadText);
        payload[IV_BYTES] ^= 1;
        String modified = "ENC(v1:" + Base64.getEncoder().encodeToString(payload) + ")";

        assertThatThrownBy(() -> ConfigSecretCipher.decrypt(modified, TEST_KEY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("配置密文认证失败");
    }

    @Test
    @DisplayName("配置解密拒绝未知版本和错误长度主密钥")
    void rejectsUnknownVersionAndWrongKeyLength() {
        assertThatThrownBy(() -> ConfigSecretCipher.decrypt("ENC(v2:AA==)", TEST_KEY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("配置密文版本不受支持");
        assertThatThrownBy(
                        () ->
                                ConfigSecretCipher.encrypt(
                                        "test-only-value", Arrays.copyOf(TEST_KEY, 31)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("主密钥必须为 32 字节");
    }
}
