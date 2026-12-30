package com.plant.eam.support;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

// 分叉进程结束时数据库钩子与 Spring 钩子并发。先让上下文中的调度器和监听完成，再交由嵌入库停机。
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public abstract class PostgresTestSupport {

    private static final EmbeddedPostgres POSTGRES = startPostgres();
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

    private static EmbeddedPostgres startPostgres() {
        try {
            EmbeddedPostgres postgres = EmbeddedPostgres.builder().setPort(0).start();
            try (var connection = postgres.getPostgresDatabase().getConnection();
                    var statement = connection.createStatement()) {
                statement.execute(
                        "create role eam_app nologin nosuperuser nocreatedb nocreaterole noinherit");
            }
            return postgres;
        } catch (Exception exception) {
            throw new IllegalStateException("启动测试用 PostgreSQL 失败", exception);
        }
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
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
