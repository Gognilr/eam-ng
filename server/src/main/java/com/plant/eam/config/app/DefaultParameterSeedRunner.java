package com.plant.eam.config.app;

import com.plant.eam.common.Ids;
import java.io.InputStream;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** dev/test 首次启动时导入默认配置包中的参数覆盖值，不覆盖管理员后续修改。 */
@Component
@Profile({"dev", "test"})
class DefaultParameterSeedRunner implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Ids ids;
    private final Clock clock;

    DefaultParameterSeedRunner(
            JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, Ids ids, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws Exception {
        ClassPathResource resource = new ClassPathResource("db/seed/default/config/params.json");
        try (InputStream input = resource.getInputStream()) {
            JsonNode items = objectMapper.readTree(input);
            for (JsonNode item : items) {
                JsonNode content = item.path("content");
                OffsetDateTime now = OffsetDateTime.now(clock);
                jdbcTemplate.update(
                        "insert into sys.cfg_param (id, created_at, updated_at, version, code, module_code, name, value_type, value, description, editable) values (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, true) on conflict (code) do update set value = excluded.value where sys.cfg_param.value is null",
                        ids.newId(),
                        now,
                        now,
                        item.path("code").asString(),
                        content.path("moduleCode").asString(),
                        item.path("name").asString(),
                        content.path("valueType").asString(),
                        content.path("value").asString(),
                        content.path("description").asString());
            }
        }
    }
}
