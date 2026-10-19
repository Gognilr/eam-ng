package com.plant.eam.audit.app;

import com.plant.eam.common.Ids;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.springframework.boot.*;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** 默认策略只在 dev/test 首次导入，不覆盖管理员配置。 */
@Component
@Profile({"dev", "test"})
class SignaturePolicySeedRunner implements ApplicationRunner {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final Ids ids;

    SignaturePolicySeedRunner(JdbcTemplate jdbc, ObjectMapper json, Clock clock, Ids ids) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.ids = ids;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws Exception {
        try (var input =
                new ClassPathResource("db/seed/default/audit/signature-policies.json")
                        .getInputStream()) {
            for (var item : json.readTree(input)) {
                var c = item.path("content");
                var now = OffsetDateTime.now(clock);
                jdbc.update(
                        "insert into sys.aud_signature_policy(id,created_at,updated_at,purpose,level,allow_sample,statement) values(?,?,?,?,?,?,?) on conflict(purpose,doc_type) do nothing",
                        ids.newId(),
                        now,
                        now,
                        item.path("code").asText(),
                        c.path("level").asText(),
                        c.path("allowSample").asBoolean(),
                        c.path("statement").isMissingNode() ? null : c.path("statement").asText());
            }
        }
    }
}
