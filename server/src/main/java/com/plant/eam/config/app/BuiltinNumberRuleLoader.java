package com.plant.eam.config.app;

import com.plant.eam.common.Ids;
import com.plant.eam.config.spi.ConfigItem;
import java.io.IOException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** 09 §1、§8：只有设备编码随应用启动补缺，其余编号由配置包导入。 */
@Component
class BuiltinNumberRuleLoader implements ApplicationRunner {
    private static final String CODE = "ASSET_EQUIP_CODE";
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Ids ids;
    private final Clock clock;

    BuiltinNumberRuleLoader(
            JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, Ids ids, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws IOException {
        var resource = new ClassPathResource("db/seed/default/config/number-rules.json");
        var items = objectMapper.readValue(resource.getContentAsByteArray(), ConfigItem[].class);
        var matches = Arrays.stream(items).filter(item -> CODE.equals(item.code())).toList();
        if (matches.size() != 1) {
            throw new IllegalStateException("默认配置中内置设备编码规则缺失或重复");
        }
        var rule = matches.getFirst();
        if (rule.content() == null || !(rule.content().get("enabled") instanceof Boolean enabled)) {
            throw new IllegalStateException("默认配置中内置设备编码规则缺少启用标志");
        }
        if (!enabled) {
            throw new IllegalStateException("默认配置中内置设备编码规则未启用");
        }
        List<Map<String, Object>> segments =
                objectMapper.convertValue(rule.content().get("segments"), new TypeReference<>() {});
        NumberRuleService.validateRule(CODE, rule.name(), segments);
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.cfg_number_rule (id, created_at, updated_at, version, code, name, segments, enabled) values (?, ?, ?, 0, ?, ?, ?::jsonb, ?) on conflict (code) do nothing",
                ids.newId(),
                now,
                now,
                CODE,
                rule.name(),
                objectMapper.writeValueAsString(segments),
                enabled);
    }
}
