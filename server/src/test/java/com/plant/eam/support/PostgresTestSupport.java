package com.plant.eam.support;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.util.Arrays;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.test.annotation.DirtiesContext.HierarchyMode;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestContextAnnotationUtils;
import org.springframework.test.context.TestExecutionListener;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DirtiesContextTestExecutionListener;

@ContextConfiguration(classes = PostgresTestSupport.Database.class)
@TestExecutionListeners(
        listeners = PostgresTestSupport.CloseAfterOuterClass.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
public abstract class PostgresTestSupport {

    // AFTER_CLASS 也会被嵌套组继承。共享外层配置时，等最外层完成后再从缓存移除并关闭上下文。
    @Order(DirtiesContextTestExecutionListener.ORDER)
    static final class CloseAfterOuterClass implements TestExecutionListener {
        @Override
        public void afterTestClass(TestContext context) {
            if (!TestContextAnnotationUtils.searchEnclosingClass(context.getTestClass())
                    && context.hasApplicationContext()) {
                context.markApplicationContextDirty(HierarchyMode.EXHAUSTIVE);
            }
        }
    }

    // 随机端口的 Tomcat 在 onRefresh 中就要用数据源。先注册库的销毁回调，再建角色并提供连接属性。
    @TestConfiguration(proxyBeanMethods = false)
    static class Database {
        @Bean(destroyMethod = "close")
        static EmbeddedPostgres embeddedPostgres() throws IOException {
            return EmbeddedPostgres.builder().setPort(0).start();
        }

        @Bean
        static BeanFactoryPostProcessor datasource(
                EmbeddedPostgres postgres, ConfigurableEnvironment environment)
                throws SQLException {
            try (var connection = postgres.getPostgresDatabase().getConnection();
                    var statement = connection.createStatement()) {
                statement.execute(
                        "create role eam_app nologin nosuperuser nocreatedb nocreaterole noinherit");
            }
            return factory ->
                    TestPropertyValues.of(
                                    "spring.datasource.url="
                                            + postgres.getJdbcUrl("postgres", "postgres"),
                                    "spring.datasource.username=postgres")
                            .applyTo(environment);
        }
    }

    private static final Path MASTER_KEY = createMasterKey();

    static {
        Runtime.getRuntime()
                .addShutdownHook(
                        new Thread(
                                () -> {
                                    try {
                                        Files.deleteIfExists(MASTER_KEY);
                                    } catch (IOException exception) {
                                        throw new IllegalStateException("清理测试主密钥失败", exception);
                                    }
                                },
                                "test-master-key-cleanup"));
    }

    @DynamicPropertySource
    static void masterKey(DynamicPropertyRegistry registry) {
        registry.add("eam.security.master-key-file", () -> MASTER_KEY.toString());
    }

    private static Path createMasterKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        try {
            Path path = Files.createTempFile("eam-test-master-", ".key");
            Files.write(path, key);
            return path;
        } catch (IOException exception) {
            throw new IllegalStateException("创建测试主密钥失败", exception);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }
}
