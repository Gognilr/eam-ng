package com.plant.eam;

import com.plant.eam.audit.api.AuditOfflineBootstrapConfiguration;
import com.plant.eam.authz.api.AuthzOfflineBootstrapConfiguration;
import com.plant.eam.common.Ids;
import com.plant.eam.config.api.ConfigOfflineBootstrapConfiguration;
import com.plant.eam.iam.api.IamOfflineBootstrapConfiguration;
import com.plant.eam.iam.api.InitialAdministratorApi;
import com.plant.eam.ops.api.OpsOfflineBootstrapConfiguration;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Arrays;
import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Q-281：受信安装器启动的离线组合，无组件扫描、Web 监听、调度器或业务提供方。 */
public final class InitialAdministratorCli {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_INPUT_FIELD_COUNT = 2;

    // hardcode-ok: Q-396仅输入技术预算，不是账号或口令业务规则。
    private static final JsonFactory BOOTSTRAP_JSON =
            JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .streamReadConstraints(
                            StreamReadConstraints.builder()
                                    .maxNestingDepth(4)
                                    .maxStringLength(16384)
                                    .maxNumberLength(32)
                                    .build())
                    .build();
    private static final JsonMapper BOOTSTRAP_MAPPER = JsonMapper.builder(BOOTSTRAP_JSON).build();

    private InitialAdministratorCli() {}

    public static void main(String[] args) {
        byte[] input = null;
        char[] password = null;
        boolean failed = false;
        try {
            if (args.length != 1) throw new IllegalArgumentException("初始化参数无效");
            Path configuration = Path.of(args[0]);
            if (!configuration.isAbsolute()
                    || !Files.isRegularFile(configuration)
                    || Files.isSymbolicLink(configuration)
                    || !"application-prod.yml".equals(configuration.getFileName().toString())) {
                throw new IllegalArgumentException("初始化配置无效");
            }
            // 先验证真实 Windows 管理员令牌，再读取材料或连接数据库。
            new IamOfflineBootstrapConfiguration()
                    .localBootstrapOperator()
                    .requireAdministratorSid();
            input = System.in.readNBytes(16385);
            // hardcode-ok: Q-416：16KiB材料输入预算，不是业务时限或口令策略。
            if (input.length == 0 || input.length > 16384)
                throw new IllegalArgumentException("初始化输入无效");
            var payload = readBootstrapInput(input);
            // hardcode-ok: Q-416：协议仅username/password两个字段。
            if (payload == null
                    || !payload.isObject()
                    || payload.size() != PROTOCOL_INPUT_FIELD_COUNT
                    || !payload.path("username").isString()
                    || !payload.path("password").isString()) {
                throw new IllegalArgumentException("初始化输入无效");
            }
            password = payload.path("password").asString().toCharArray();
            StandardEnvironment environment = new StandardEnvironment();
            // 只从已核对的安装配置取材料，忽略调用进程对 Spring/日志/连接的环境覆盖。
            environment
                    .getPropertySources()
                    .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
            environment
                    .getPropertySources()
                    .remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
            environment
                    .getPropertySources()
                    .addFirst(
                            new MapPropertySource(
                                    "offlineBootstrapBoundary",
                                    Map.of(
                                            "spring.config.location",
                                            "classpath:/application.yml," + configuration.toUri(),
                                            "spring.profiles.active",
                                            "prod,offline-bootstrap",
                                            "spring.main.web-application-type",
                                            "none",
                                            "logging.level.root",
                                            "OFF",
                                            "logging.file.name",
                                            "",
                                            "logging.file.path",
                                            "",
                                            "eam.security.master-key-file",
                                            configuration
                                                    .getParent()
                                                    .resolve("master.key")
                                                    .toString())));
            try (var context =
                    new SpringApplicationBuilder(OfflineConfiguration.class)
                            .environment(environment)
                            .web(WebApplicationType.NONE)
                            .bannerMode(Banner.Mode.OFF)
                            .logStartupInfo(false)
                            .profiles("prod", "offline-bootstrap")
                            .properties(
                                    Map.of(
                                            "spring.config.location",
                                            "classpath:/application.yml," + configuration.toUri(),
                                            "logging.level.root",
                                            "OFF",
                                            "logging.level.com.zaxxer.hikari",
                                            "OFF"))
                            .run()) {
                context.getBean(InitialAdministratorApi.class)
                        .initialize(payload.path("username").asString(), password);
            }
            System.out.println("INITIAL_ADMINISTRATOR_CREATED_PASSWORD_CHANGE_REQUIRED");
        } catch (Exception exception) {
            System.err.println("首次管理员初始化未完成；保留现场，不显示材料或底层异常");
            failed = true;
        } finally {
            if (input != null) Arrays.fill(input, (byte) 0);
            if (password != null) Arrays.fill(password, '\0');
        }
        if (failed) System.exit(1);
    }

    private static JsonNode readBootstrapInput(byte[] input) throws IOException {
        // 规格：08 / Q-396；重复字段/尾随文档/非法UTF8均在连接数据库前拒绝。
        String text =
                StandardCharsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(input))
                        .toString();
        try (var parser = BOOTSTRAP_JSON.createParser(text)) {
            JsonNode payload = BOOTSTRAP_MAPPER.readTree(parser);
            if (parser.nextToken() != null) throw new IOException("初始化输入无效");
            return payload;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Profile("offline-bootstrap")
    @org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication
    @EnableTransactionManagement
    @Import({
        IamOfflineBootstrapConfiguration.class,
        ConfigOfflineBootstrapConfiguration.class,
        AuthzOfflineBootstrapConfiguration.class,
        AuditOfflineBootstrapConfiguration.class,
        OpsOfflineBootstrapConfiguration.class
    })
    public static class OfflineConfiguration {
        @Bean
        Clock offlineClock() {
            return Clock.systemUTC();
        }

        @Bean
        Ids offlineIds(Clock clock) {
            return new Ids(clock);
        }

        @Bean
        ObjectMapper offlineJson() {
            return new ObjectMapper();
        }

        @Bean(destroyMethod = "close")
        HikariDataSource offlineDataSource(Environment environment) {
            String url = environment.getRequiredProperty("spring.datasource.url");
            // hardcode-ok: 08 已锁定的专用部署实例与数据库；不允许材料指定厂外连接。
            if (!"jdbc:postgresql://127.0.0.1:5432/eam".equals(url)
                    || !"eam_app"
                            .equals(
                                    environment.getRequiredProperty(
                                            "spring.datasource.username"))) {
                throw new IllegalStateException("初始化必须使用专用本机数据库身份");
            }
            HikariDataSource source = new HikariDataSource();
            source.setJdbcUrl(url);
            source.setUsername("eam_app");
            source.setPassword(environment.getRequiredProperty("spring.datasource.password"));
            source.setSchema("sys");
            source.setMaximumPoolSize(2); // Q-281：只服务串行离线引导，不采用 Web 连接池。
            source.setMinimumIdle(0);
            source.setConnectionTimeout(10000);
            return source;
        }

        @Bean(initMethod = "migrate")
        Flyway offlineFlyway(DataSource source, Environment environment) {
            new IamOfflineBootstrapConfiguration().requireEmptyDatabase(new JdbcTemplate(source));
            if (!"eam_owner".equals(environment.getRequiredProperty("spring.flyway.user"))) {
                throw new IllegalStateException("初始化迁移身份无效");
            }
            return Flyway.configure()
                    .dataSource(
                            environment.getRequiredProperty("spring.datasource.url"),
                            "eam_owner",
                            environment.getRequiredProperty("spring.flyway.password"))
                    .defaultSchema("public")
                    .locations("classpath:db/migration")
                    .load();
        }

        @Bean
        @DependsOn("offlineFlyway")
        JdbcTemplate offlineJdbc(DataSource source) {
            return new JdbcTemplate(source);
        }

        @Bean
        PlatformTransactionManager offlineTransactions(DataSource source) {
            return new JdbcTransactionManager(source);
        }
    }
}
