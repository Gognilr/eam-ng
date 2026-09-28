package com.plant.eam.attr.app;

import com.plant.eam.attr.api.AttrMigrationAccepted;
import com.plant.eam.attr.api.AttrMigrationExample;
import com.plant.eam.attr.api.AttrMigrationPreview;
import com.plant.eam.attr.api.AttrMigrationStatus;
import com.plant.eam.attr.domain.AttrErrors;
import com.plant.eam.attr.spi.AttrMigrationProvider;
import com.plant.eam.attr.spi.MigrationExample;
import com.plant.eam.attr.spi.MigrationImpact;
import com.plant.eam.attr.spi.MigrationPlan;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class AttrMigrationService {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final List<AttrMigrationProvider> providers;
    private final Ids ids;
    private final Clock clock;
    private final AttrAuditWriter auditWriter;

    public AttrMigrationService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            List<AttrMigrationProvider> providers,
            Ids ids,
            Clock clock,
            AttrAuditWriter auditWriter) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.providers = List.copyOf(providers);
        this.ids = ids;
        this.clock = clock;
        this.auditWriter = auditWriter;
    }

    @Transactional
    public AttrMigrationPreview preview(
            UUID templateId, UUID fromVersionId, UUID toVersionId, JsonNode mapping) {
        MigrationContext context = context(templateId, fromVersionId, toVersionId, mapping);
        AttrMigrationProvider provider = provider(context.targetKind());
        MigrationImpact impact;
        try {
            impact = provider.preview(context.plan(), AttrActor.current().id());
        } catch (IllegalArgumentException exception) {
            throw new BizException(AttrErrors.MIGRATION_MAPPING_INVALID, "目标字段冲突或当前写范围不完整");
        }
        if (impact == null) {
            throw new BizException(AttrErrors.MIGRATION_MAPPING_INVALID, "迁移预览未返回结果");
        }
        UUID migrationId = ids.newId();
        AttrActor actor = AttrActor.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                """
                        insert into sys.attr_migration
                            (id, created_at, created_by, version, template_id, from_version_id,
                             to_version_id, mapping, status, affected_count)
                        values (?, ?, ?, 0, ?, ?, ?, ?::jsonb, 'PREVIEWED', ?)
                        """,
                migrationId,
                now,
                actor.id(),
                templateId,
                fromVersionId,
                toVersionId,
                json(mapping),
                impact.affectedCount());
        auditWriter.write(
                "ATTR_MIGRATION_PREVIEW",
                "ATTR_MIGRATION",
                migrationId,
                "已完成属性迁移预览",
                Map.of(
                        "templateId", templateId,
                        "fromVersionId", fromVersionId,
                        "toVersionId", toVersionId,
                        "affectedCount", impact.affectedCount(),
                        "mapping", mapping));
        List<AttrMigrationExample> examples =
                impact.examples().stream().map(AttrMigrationService::apiExample).toList();
        return new AttrMigrationPreview(
                migrationId,
                templateId,
                fromVersionId,
                toVersionId,
                "PREVIEWED",
                impact.affectedCount(),
                null,
                examples,
                null,
                0);
    }

    @Transactional
    public AttrMigrationAccepted markRunning(UUID migrationId) {
        MigrationRow migration = requiredMigration(migrationId, true);
        if (!"PREVIEWED".equals(migration.status())) {
            throw new BizException(AttrErrors.MIGRATION_STATE_CONFLICT);
        }
        AttrActor actor = AttrActor.current();
        int changed =
                jdbcTemplate.update(
                        """
                                update sys.attr_migration
                                set status = 'RUNNING', done_count = 0, updated_at = ?, updated_by = ?, version = version + 1
                                where id = ? and status = 'PREVIEWED' and version = ?
                                """,
                        OffsetDateTime.now(clock),
                        actor.id(),
                        migrationId,
                        migration.version());
        if (changed != 1) {
            throw new BizException(AttrErrors.MIGRATION_STATE_CONFLICT);
        }
        auditWriter.write(
                "ATTR_MIGRATION_RUN",
                "ATTR_MIGRATION",
                migrationId,
                "已启动属性迁移",
                Map.of("affectedCount", migration.affectedCount()));
        return new AttrMigrationAccepted(migrationId, "RUNNING");
    }

    @Transactional(readOnly = true)
    public AttrMigrationStatus status(UUID migrationId) {
        MigrationRow migration = requiredMigration(migrationId, false);
        return new AttrMigrationStatus(
                migration.id(),
                migration.templateId(),
                migration.fromVersionId(),
                migration.toVersionId(),
                migration.status(),
                migration.affectedCount(),
                migration.doneCount(),
                List.of(),
                summary(migration.errorSummary()),
                migration.version());
    }

    @Transactional
    public void perform(UUID migrationId) {
        MigrationRow migration = requiredMigration(migrationId, true);
        if (!"RUNNING".equals(migration.status())) {
            return;
        }
        MigrationContext context =
                context(
                        migration.templateId(),
                        migration.fromVersionId(),
                        migration.toVersionId(),
                        migration.mapping());
        provider(context.targetKind()).migrate(context.plan(), migration.createdBy());
        jdbcTemplate.update(
                """
                        update sys.attr_migration
                        set status = 'DONE', done_count = affected_count, error_summary = null,
                            updated_at = ?, updated_by = null, version = version + 1
                        where id = ? and status = 'RUNNING'
                        """,
                OffsetDateTime.now(clock),
                migrationId);
        auditWriter.writeAs(
                "ATTR_MIGRATION_DONE",
                "ATTR_MIGRATION",
                migrationId,
                migration.createdBy(),
                null,
                "属性迁移已完成",
                Map.of("affectedCount", migration.affectedCount()));
    }

    @Transactional
    public void fail(UUID migrationId) {
        MigrationRow migration = requiredMigration(migrationId, true);
        if (!"RUNNING".equals(migration.status())) {
            return;
        }
        AttrActor actor = AttrActor.currentOr(migration.createdBy());
        jdbcTemplate.update(
                """
                        update sys.attr_migration
                        set status = 'FAILED', done_count = 0, error_summary = ?::jsonb,
                            updated_at = ?, updated_by = ?, version = version + 1
                        where id = ? and status = 'RUNNING'
                        """,
                json("迁移未完成"),
                OffsetDateTime.now(clock),
                actor.id(),
                migrationId);
        auditWriter.writeAs(
                "ATTR_MIGRATION_FAILED",
                "ATTR_MIGRATION",
                migrationId,
                migration.createdBy(),
                null,
                "属性迁移未完成",
                Map.of("affectedCount", migration.affectedCount()));
    }

    private MigrationContext context(
            UUID templateId, UUID fromVersionId, UUID toVersionId, JsonNode mapping) {
        TemplateContext template =
                jdbcTemplate
                        .query(
                                "select id, target_kind, target_ref from sys.attr_template where id = ? and enabled = true",
                                (rs, rowNum) ->
                                        new TemplateContext(
                                                rs.getObject("id", UUID.class),
                                                rs.getString("target_kind"),
                                                rs.getString("target_ref")),
                                templateId)
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(AttrErrors.TEMPLATE_NOT_FOUND));
        VersionDefinition from = versionDefinition(fromVersionId, templateId);
        VersionDefinition to = versionDefinition(toVersionId, templateId);
        if (from.id().equals(to.id())
                || !("PUBLISHED".equals(from.status()) || "RETIRED".equals(from.status()))
                || !"PUBLISHED".equals(to.status())) {
            throw new BizException(AttrErrors.MIGRATION_MAPPING_INVALID, "新旧版本状态无效");
        }
        MappingOperation operation = validateMapping(from.definition(), to.definition(), mapping);
        provider(template.targetKind());
        return new MigrationContext(
                template.targetKind(),
                new MigrationPlan(
                        templateId,
                        fromVersionId,
                        toVersionId,
                        template.targetKind(),
                        template.targetRef(),
                        mapping.deepCopy()),
                operation);
    }

    private VersionDefinition versionDefinition(UUID versionId, UUID templateId) {
        return jdbcTemplate
                .query(
                        "select id, template_id, status, definition::text as definition from sys.attr_template_version where id = ? and template_id = ?",
                        (rs, rowNum) ->
                                new VersionDefinition(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("template_id", UUID.class),
                                        rs.getString("status"),
                                        readJson(rs.getString("definition"))),
                        versionId,
                        templateId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(AttrErrors.VERSION_NOT_FOUND));
    }

    private static MappingOperation validateMapping(
            JsonNode fromDefinition, JsonNode toDefinition, JsonNode mapping) {
        if (mapping == null || !mapping.isObject()) {
            throw new BizException(AttrErrors.MIGRATION_MAPPING_INVALID, "mapping 必须是对象");
        }
        JsonNode operations = mapping.get("operations");
        if (operations == null || !operations.isArray() || operations.size() != 1) {
            throw new BizException(AttrErrors.MIGRATION_MAPPING_INVALID, "首期只允许一个迁移操作");
        }
        JsonNode operation = operations.get(0);
        String type = string(operation, "type");
        String from = string(operation, "from");
        String to = string(operation, "to");
        if (!"RENAME_FIELD".equals(type)
                || !validFieldCode(from)
                || !validFieldCode(to)
                || from.equals(to)) {
            throw new BizException(AttrErrors.MIGRATION_MAPPING_INVALID, "迁移操作类型或字段编码无效");
        }
        JsonNode fromField = rootField(fromDefinition, from);
        JsonNode toField = rootField(toDefinition, to);
        if (fromField == null
                || toField == null
                || !string(fromField, "type").equals(string(toField, "type"))) {
            throw new BizException(AttrErrors.MIGRATION_MAPPING_INVALID, "来源和目标必须是同类型顶层字段");
        }
        return new MappingOperation(from, to);
    }

    private static JsonNode rootField(JsonNode definition, String code) {
        JsonNode fields = definition.get("fields");
        if (fields == null || !fields.isArray()) {
            return null;
        }
        for (JsonNode field : fields) {
            if (code.equals(string(field, "code"))) {
                return field;
            }
        }
        return null;
    }

    private AttrMigrationProvider provider(String targetKind) {
        List<AttrMigrationProvider> matches =
                providers.stream()
                        .filter(provider -> targetKind.equals(provider.targetKind()))
                        .toList();
        if (matches.size() != 1) {
            throw new BizException(AttrErrors.MIGRATION_PROVIDER_UNAVAILABLE);
        }
        return matches.get(0);
    }

    private MigrationRow requiredMigration(UUID id, boolean lock) {
        String query =
                lock
                        ? """
                                select id, created_by, template_id, from_version_id, to_version_id,
                                       mapping::text as mapping, status, affected_count, done_count,
                                       error_summary::text as error_summary, version
                                from sys.attr_migration where id = ? for update
                                """
                        : """
                                select id, created_by, template_id, from_version_id, to_version_id,
                                       mapping::text as mapping, status, affected_count, done_count,
                                       error_summary::text as error_summary, version
                                from sys.attr_migration where id = ?
                                """;
        return jdbcTemplate.query(query, (rs, rowNum) -> mapMigration(rs), id).stream()
                .findFirst()
                .orElseThrow(() -> new BizException(AttrErrors.MIGRATION_NOT_FOUND));
    }

    private MigrationRow mapMigration(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new MigrationRow(
                rs.getObject("id", UUID.class),
                rs.getObject("created_by", UUID.class),
                rs.getObject("template_id", UUID.class),
                rs.getObject("from_version_id", UUID.class),
                rs.getObject("to_version_id", UUID.class),
                readJson(rs.getString("mapping")),
                rs.getString("status"),
                (Integer) rs.getObject("affected_count"),
                (Integer) rs.getObject("done_count"),
                rs.getString("error_summary"),
                rs.getLong("version"));
    }

    private JsonNode readJson(String value) {
        try {
            return objectMapper.readTree(value);
        } catch (Exception exception) {
            throw new IllegalStateException("属性迁移数据不是有效 JSON", exception);
        }
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new IllegalStateException("属性迁移数据无法序列化", exception);
        }
    }

    private String summary(String json) {
        if (json == null) {
            return null;
        }
        JsonNode value = readJson(json);
        return value.isTextual() ? value.asString() : value.path("message").asString(null);
    }

    private static AttrMigrationExample apiExample(MigrationExample example) {
        return new AttrMigrationExample(
                example.from(), example.to(), example.fromValue(), example.toValue());
    }

    private static String string(JsonNode node, String key) {
        if (node == null || node.get(key) == null || !node.get(key).isTextual()) {
            return null;
        }
        return node.get(key).asString();
    }

    private static boolean validFieldCode(String code) {
        return code != null && code.matches("^[a-z][A-Za-z0-9]*$");
    }

    private record TemplateContext(UUID id, String targetKind, String targetRef) {}

    private record VersionDefinition(
            UUID id, UUID templateId, String status, JsonNode definition) {}

    private record MappingOperation(String from, String to) {}

    private record MigrationContext(
            String targetKind, MigrationPlan plan, MappingOperation operation) {}

    private record MigrationRow(
            UUID id,
            UUID createdBy,
            UUID templateId,
            UUID fromVersionId,
            UUID toVersionId,
            JsonNode mapping,
            String status,
            Integer affectedCount,
            Integer doneCount,
            String errorSummary,
            long version) {}
}
