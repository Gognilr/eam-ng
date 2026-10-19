package com.plant.eam.common.config.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.EamApplication;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.mock.env.MockEnvironment;

class ConfigEncryptionEnvironmentPostProcessorTest {

    @TempDir Path temporaryDirectory;

    @Test
    @DisplayName("配置环境加载前解密 ENC 值")
    void decryptsConfiguredSecretBeforeBinding() throws Exception {
        byte[] key = new byte[32];
        Path keyFile = temporaryDirectory.resolve("master.key");
        Files.write(keyFile, key);
        MockEnvironment environment =
                new MockEnvironment()
                        .withProperty(
                                "spring.datasource.password",
                                ConfigSecretCipher.encrypt("test-only-password", key))
                        .withProperty(
                                ConfigEncryptionEnvironmentPostProcessor.MASTER_KEY_PATH_PROPERTY,
                                keyFile.toString());

        new ConfigEncryptionEnvironmentPostProcessor()
                .postProcessEnvironment(environment, new SpringApplication(EamApplication.class));

        assertThat(environment.getProperty("spring.datasource.password"))
                .isEqualTo("test-only-password");
    }

    @Test
    @DisplayName("没有 ENC 值时不读取不存在的主密钥文件")
    void doesNotLoadKeyUnlessEncryptedPropertyExists() {
        MockEnvironment environment =
                new MockEnvironment()
                        .withProperty("app.label", "development")
                        .withProperty(
                                ConfigEncryptionEnvironmentPostProcessor.MASTER_KEY_PATH_PROPERTY,
                                temporaryDirectory.resolve("missing.key").toString());

        new ConfigEncryptionEnvironmentPostProcessor()
                .postProcessEnvironment(environment, new SpringApplication(EamApplication.class));

        assertThat(environment.getProperty("app.label")).isEqualTo("development");
    }

    @Test
    @DisplayName("主密钥文件缺失时密文配置使启动失败且不输出口令")
    void missingKeyFailsWithoutExposingSecret() {
        String encrypted = ConfigSecretCipher.encrypt("test-only-password", new byte[32]);
        MockEnvironment environment =
                new MockEnvironment()
                        .withProperty("spring.datasource.password", encrypted)
                        .withProperty(
                                ConfigEncryptionEnvironmentPostProcessor.MASTER_KEY_PATH_PROPERTY,
                                temporaryDirectory.resolve("missing.key").toString());

        assertThatThrownBy(
                        () ->
                                new ConfigEncryptionEnvironmentPostProcessor()
                                        .postProcessEnvironment(
                                                environment,
                                                new SpringApplication(EamApplication.class)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("无法读取配置主密钥文件")
                .hasMessageNotContaining("test-only-password");
    }
}
