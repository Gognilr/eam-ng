package com.plant.eam.common.config.crypto;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;

/** Decrypts effective ENC(...) configuration values before configuration binding. */
public final class ConfigEncryptionEnvironmentPostProcessor
        implements EnvironmentPostProcessor, Ordered {

    static final String MASTER_KEY_PATH_PROPERTY = "eam.security.master-key-file";
    static final String DEFAULT_MASTER_KEY_PATH = "C:/EAM/config/master.key";

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(
            ConfigurableEnvironment environment, SpringApplication application) {
        Set<String> propertyNames = new LinkedHashSet<>();
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (source instanceof EnumerablePropertySource<?> enumerable) {
                propertyNames.addAll(Set.of(enumerable.getPropertyNames()));
            }
        }

        Map<String, Object> encryptedProperties = new TreeMap<>();
        for (String name : propertyNames) {
            String value = environment.getProperty(name);
            if (value != null && value.startsWith("ENC(")) {
                encryptedProperties.put(name, value);
            }
        }
        if (encryptedProperties.isEmpty()) {
            return;
        }

        String keyPathValue =
                environment.getProperty(MASTER_KEY_PATH_PROPERTY, DEFAULT_MASTER_KEY_PATH);
        final Path keyPath;
        try {
            keyPath = Path.of(keyPathValue);
        } catch (InvalidPathException exception) {
            throw new IllegalStateException("配置主密钥路径无效");
        }
        byte[] masterKey = MasterKeyLoader.load(keyPath);
        boolean published = false;
        try {
            encryptedProperties.replaceAll(
                    (name, value) -> ConfigSecretCipher.decrypt((String) value, masterKey));
            environment
                    .getPropertySources()
                    .addFirst(
                            new MapPropertySource(
                                    "eamDecryptedConfiguration", encryptedProperties));
            published = true;
        } finally {
            // 规格：08 / Q-392；只清本次持有密钥，框架成功配置仍须保留使用。
            Arrays.fill(masterKey, (byte) 0);
            if (!published) encryptedProperties.clear();
        }
    }
}
