package com.plant.eam.demo.app;

import java.io.InputStream;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile({"dev", "test"})
class DemoDocTypeSeedRunner implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    DemoDocTypeSeedRunner(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws Exception {
        try (InputStream input =
                new ClassPathResource("db/seed/default/lifecycle/doc-types.json")
                        .getInputStream()) {
            for (JsonNode item : objectMapper.readTree(input)) {
                JsonNode content = item.path("content");
                List<String> values = new ArrayList<>();
                content.path("scopeOrgFields").forEach(value -> values.add(value.asString()));
                jdbcTemplate.execute(
                        (ConnectionCallback<Integer>)
                                connection -> {
                                    java.sql.Array scopeFields =
                                            connection.createArrayOf(
                                                    "varchar", values.toArray(String[]::new));
                                    try (PreparedStatement statement =
                                            connection.prepareStatement(
                                                    "insert into sys.lc_doc_type (code, module_code, name, table_name, scope_org_fields, specialty_field, domain_field, route_template, deprecated) values (?, ?, ?, ?, ?, ?, ?, ?, false) on conflict (code) do nothing")) {
                                        statement.setString(1, item.path("code").asString());
                                        statement.setString(
                                                2, content.path("moduleCode").asString());
                                        statement.setString(3, item.path("name").asString());
                                        statement.setString(
                                                4, content.path("tableName").asString());
                                        statement.setArray(5, scopeFields);
                                        statement.setNull(6, java.sql.Types.VARCHAR);
                                        statement.setNull(7, java.sql.Types.VARCHAR);
                                        statement.setString(
                                                8, content.path("routeTemplate").asString());
                                        return statement.executeUpdate();
                                    } finally {
                                        scopeFields.free();
                                    }
                                });
            }
        }
    }
}
