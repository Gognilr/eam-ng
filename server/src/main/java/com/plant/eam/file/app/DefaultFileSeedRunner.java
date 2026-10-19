package com.plant.eam.file.app;

import com.plant.eam.common.Ids;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile({"dev", "test"})
class DefaultFileSeedRunner implements ApplicationRunner {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_PERCENT_MAX = 100;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Ids ids;
    private final Clock clock;
    private final Path storageRoot;

    DefaultFileSeedRunner(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            Ids ids,
            Clock clock,
            @Value("${eam.file.storage-root}") String storageRoot) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.ids = ids;
        this.clock = clock;
        this.storageRoot = Path.of(storageRoot).toAbsolutePath().normalize();
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws Exception {
        Files.createDirectories(storageRoot);
        OffsetDateTime now = OffsetDateTime.now(clock);
        for (JsonNode item : read("db/seed/default/file/volumes.json")) {
            JsonNode content = item.path("content");
            var warn = content.path("warnPercent");
            // hardcode-ok: Q-326/Q-416：100为百分比数学上界，告警比例来自种子。
            if (!warn.isIntegralNumber()
                    || !warn.canConvertToInt()
                    || warn.asInt() < 1
                    || warn.asInt() > PROTOCOL_PERCENT_MAX) {
                throw new IllegalStateException("文件卷默认配置缺少有效容量告警比例");
            }
            jdbcTemplate.update(
                    "insert into sys.file_volume (id, created_at, updated_at, version, code, name, root_path, kind, status, warn_percent, description) values (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?) on conflict (code) do nothing",
                    ids.newId(),
                    now,
                    now,
                    item.path("code").asString(),
                    item.path("name").asString(),
                    storageRoot.toString(),
                    content.path("kind").asString(),
                    content.path("status").asString(),
                    warn.asInt(),
                    content.path("description").asString());
        }
        for (JsonNode item : read("db/seed/default/file/categories.json")) {
            JsonNode content = item.path("content");
            List<String> allowedTypes = new ArrayList<>();
            content.path("allowedTypes").forEach(value -> allowedTypes.add(value.asString()));
            jdbcTemplate.update(
                    connection -> {
                        var statement =
                                connection.prepareStatement(
                                        "insert into sys.file_category_rule (id, created_at, updated_at, version, category, volume_code, path_pattern, max_size_mb, allowed_types, thumbnail, encrypt, image_max_edge) values (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?) on conflict (category) do nothing");
                        statement.setObject(1, ids.newId());
                        statement.setObject(2, now);
                        statement.setObject(3, now);
                        statement.setString(4, item.path("code").asString());
                        statement.setString(5, content.path("volumeCode").asString());
                        statement.setString(6, content.path("pathPattern").asString());
                        statement.setInt(7, content.path("maxSizeMb").asInt());
                        statement.setArray(
                                8,
                                connection.createArrayOf(
                                        "varchar", allowedTypes.toArray(String[]::new)));
                        statement.setBoolean(9, content.path("thumbnail").asBoolean());
                        statement.setBoolean(10, content.path("encrypt").asBoolean());
                        if (content.path("imageMaxEdge").isMissingNode()
                                || content.path("imageMaxEdge").isNull()) {
                            statement.setNull(11, java.sql.Types.INTEGER);
                        } else {
                            statement.setInt(11, content.path("imageMaxEdge").asInt());
                        }
                        return statement;
                    });
        }
    }

    private List<JsonNode> read(String path) throws Exception {
        ClassPathResource resource = new ClassPathResource(path);
        try (InputStream input = resource.getInputStream()) {
            List<JsonNode> items = new ArrayList<>();
            objectMapper.readTree(input).forEach(items::add);
            return items;
        }
    }
}
