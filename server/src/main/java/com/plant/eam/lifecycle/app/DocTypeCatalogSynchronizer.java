package com.plant.eam.lifecycle.app;

import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleDocTypeDef;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class DocTypeCatalogSynchronizer implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;
    private final List<EamModule> modules;

    DocTypeCatalogSynchronizer(JdbcTemplate jdbcTemplate, List<EamModule> modules) {
        this.jdbcTemplate = jdbcTemplate;
        this.modules = List.copyOf(modules);
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Map<String, ModuleDocTypeDef> definitions =
                modules.stream()
                        .flatMap(module -> module.docTypes().stream())
                        .sorted(Comparator.comparing(ModuleDocTypeDef::code))
                        .collect(
                                Collectors.toMap(
                                        ModuleDocTypeDef::code,
                                        Function.identity(),
                                        (left, right) -> {
                                            throw new IllegalStateException("单据类型编码在多个模块中重复声明");
                                        }));
        definitions.values().forEach(this::register);
    }

    private void register(ModuleDocTypeDef definition) {
        jdbcTemplate.execute(
                (ConnectionCallback<Integer>)
                        connection -> {
                            Array scopeFields =
                                    connection.createArrayOf(
                                            "varchar",
                                            definition.scopeOrgFields().toArray(String[]::new));
                            Array attachmentCategories =
                                    connection.createArrayOf(
                                            "varchar",
                                            definition
                                                    .attachmentCategoryCodes()
                                                    .toArray(String[]::new));
                            try (PreparedStatement statement =
                                    connection.prepareStatement(
                                            """
                                                    insert into sys.lc_doc_type
                                                        (code, module_code, name, table_name, scope_org_fields,
                                                         specialty_field, domain_field, number_rule_code, route_template,
                                                         attachment_category_codes, deprecated)
                                                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, false)
                                                    on conflict (code) do update set
                                                        module_code = excluded.module_code,
                                                        name = excluded.name,
                                                        table_name = excluded.table_name,
                                                        scope_org_fields = excluded.scope_org_fields,
                                                        specialty_field = excluded.specialty_field,
                                                        domain_field = excluded.domain_field,
                                                        route_template = excluded.route_template,
                                                        attachment_category_codes = excluded.attachment_category_codes,
                                                        deprecated = false
                                                    """)) {
                                statement.setString(1, definition.code());
                                statement.setString(2, definition.moduleCode());
                                statement.setString(3, definition.name());
                                statement.setString(4, definition.table());
                                statement.setArray(5, scopeFields);
                                statement.setString(6, definition.specialtyField());
                                statement.setString(7, definition.domainField());
                                statement.setString(8, definition.defaultNumberRule());
                                statement.setString(9, definition.routeTemplate());
                                statement.setArray(10, attachmentCategories);
                                return statement.executeUpdate();
                            } finally {
                                scopeFields.free();
                                attachmentCategories.free();
                            }
                        });
    }
}
