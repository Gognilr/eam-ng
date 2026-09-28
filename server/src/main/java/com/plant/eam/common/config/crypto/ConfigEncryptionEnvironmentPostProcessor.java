package com.plant.eam.common.config.crypto;

import java.nio.file.Path;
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
        byte[] masterKey = MasterKeyLoader.load(Path.of(keyPathValue));
        encryptedProperties.replaceAll(
                (name, value) -> ConfigSecretCipher.decrypt((String) value, masterKey));
        environment
                .getPropertySources()
                .addFirst(new MapPropertySource("eamDecryptedConfiguration", encryptedProperties));
    }
}
