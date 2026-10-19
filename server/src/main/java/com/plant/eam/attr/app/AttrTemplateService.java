package com.plant.eam.attr.app;

import com.plant.eam.attr.api.AttrTemplateApi;
import com.plant.eam.attr.api.AttrTemplateDetail;
import com.plant.eam.attr.api.AttrTemplateSummary;
import com.plant.eam.attr.api.AttrVersionView;
import com.plant.eam.attr.api.FieldIndexEntry;
import com.plant.eam.attr.api.TemplateVersionRef;
import com.plant.eam.attr.api.ValidationResult;
import com.plant.eam.attr.domain.AttrErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class AttrTemplateService implements AttrTemplateApi {

    private static final int TEMPLATE_CODE_MAX_LENGTH = 64;
    private static final int TEMPLATE_NAME_MAX_LENGTH = 100;
    private static final int TARGET_REF_MAX_LENGTH = 64;
    private static final int TEMPLATE_DESCRIPTION_MAX_LENGTH = 300;
    private static final TypeReference<Map<String, Object>> DEFINITION_TYPE =
            new TypeReference<>() {};

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final AttrDefinitionProcessor definitionProcessor;
    private final Ids ids;
    private final Clock clock;
    private final AttrAuditWriter auditWriter;

    public AttrTemplateService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            AttrDefinitionProcessor definitionProcessor,
            Ids ids,
            Clock clock,
            AttrAuditWriter auditWriter) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.definitionProcessor = definitionProcessor;
        this.ids = ids;
        this.clock = clock;
        this.auditWriter = auditWriter;
    }

    @Transactional(readOnly = true)
    public List<AttrTemplateSummary> templates() {
        return jdbcTemplate.query(
                """
                        select t.id, t.code, t.name, t.target_kind, t.target_ref,
                               t.current_version_id, v.version_no as current_version_no,
                               t.description, t.enabled, t.version
                        from sys.attr_template t
                        left join sys.attr_template_version v on v.id = t.current_version_id
                        order by t.target_kind, t.code
                        """,
                (rs, rowNum) ->
                        new AttrTemplateSummary(
                                rs.getObject("id", UUID.class),
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getString("target_kind"),
                                rs.getString("target_ref"),
                                rs.getObject("current_version_id", UUID.class),
                                rs.getObject("current_version_no", Integer.class),
                                rs.getString("description"),
                                rs.getBoolean("enabled"),
                                rs.getLong("version")));
    }

    @Transactional(readOnly = true)
    public AttrTemplateDetail detail(UUID templateId) {
        TemplateRow template = requiredTemplate(templateId, false);
        return detail(template);
    }

    @Transactional
    public AttrTemplateDetail createTemplate(
            String code,
            String name,
            String targetKind,
            String targetRef,
            String description,
            JsonNode definition) {
        requireTemplateFields(code, name, targetKind, targetRef, description);
        validateDefinition(definition);
        AttrActor actor = AttrActor.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID templateId = ids.newId();
        UUID versionId = ids.newId();
        try {
            jdbcTemplate.update(
                    """
                            insert into sys.attr_template
                                (id, created_at, created_by, version, code, name, target_kind, target_ref, description, enabled)
                            values (?, ?, ?, 0, ?, ?, ?, ?, ?, true)
                            """,
                    templateId,
                    now,
                    actor.id(),
                    code,
                    name,
                    targetKind,
                    targetRef,
                    description);
            jdbcTemplate.update(
                    """
                            insert into sys.attr_template_version
                                (id, created_at, created_by, version, template_id, version_no, status, definition)
                            values (?, ?, ?, 0, ?, 1, 'DRAFT', ?::jsonb)
                            """,
                    versionId,
                    now,
                    actor.id(),
                    templateId,
                    json(definition));
        } catch (DataIntegrityViolationException exception) {
            throw new BizException(AttrErrors.TEMPLATE_CONFLICT);
        }
        auditWriter.write(
                "ATTR_TEMPLATE_CREATE",
                "ATTR_TEMPLATE",
                templateId,
                "已创建属性模板",
                Map.of(
                        "code",
                        code,
                        "targetKind",
                        targetKind,
                        "targetRef",
                        targetRef == null ? "" : targetRef));
        return detail(templateId);
    }

    @Transactional
    public AttrVersionView createDraft(UUID templateId, String changeNote) {
        TemplateRow template = requiredTemplate(templateId, true);
        if (template.currentVersionId() == null) {
            throw new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
        }
        if (hasDraft(templateId)) {
            throw new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
        }
        VersionRow published = requiredVersion(template.currentVersionId(), false);
        if (!"PUBLISHED".equals(published.status())) {
            throw new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
        }
        Integer nextNo =
                jdbcTemplate.queryForObject(
                        "select coalesce(max(version_no), 0) + 1 from sys.attr_template_version where template_id = ?",
                        Integer.class,
                        templateId);
        AttrActor actor = AttrActor.current();
        UUID versionId = ids.newId();
        jdbcTemplate.update(
                """
                        insert into sys.attr_template_version
                            (id, created_at, created_by, version, template_id, version_no, status, definition, change_note)
                        values (?, ?, ?, 0, ?, ?, 'DRAFT', ?::jsonb, ?)
                        """,
                versionId,
                OffsetDateTime.now(clock),
                actor.id(),
                templateId,
                nextNo,
                json(published.definition()),
                changeNote);
        auditWriter.write(
                "ATTR_TEMPLATE_VERSION_CREATE",
                "ATTR_TEMPLATE",
                templateId,
                "已创建属性模板草稿版本",
                Map.of(
                        "versionId",
                        versionId,
                        "versionNo",
                        nextNo,
                        "changeNote",
                        textOrEmpty(changeNote)));
        return requiredVersionView(versionId);
    }

    @Transactional
    public AttrVersionView updateDraft(
            UUID versionId, JsonNode definition, String changeNote, Long expectedVersion) {
        if (expectedVersion == null || expectedVersion < 0) {
            throw new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
        }
        VersionRow current = requiredVersion(versionId, true);
        if (!"DRAFT".equals(current.status()) || current.version() != expectedVersion) {
            throw new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
        }
        validateDefinition(definition);
        AttrActor actor = AttrActor.current();
        int changed =
                jdbcTemplate.update(
                        """
                                update sys.attr_template_version
                                set definition = ?::jsonb, change_note = ?, updated_at = ?, updated_by = ?, version = version + 1
                                where id = ? and status = 'DRAFT' and version = ?
                                """,
                        json(definition),
                        changeNote,
                        OffsetDateTime.now(clock),
                        actor.id(),
                        versionId,
                        expectedVersion);
        if (changed != 1) {
            throw new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
        }
        auditWriter.write(
                "ATTR_TEMPLATE_VERSION_UPDATE",
                "ATTR_TEMPLATE",
                current.templateId(),
                "已修改属性模板草稿",
                Map.of(
                        "versionId",
                        versionId,
                        "versionNo",
                        current.versionNo(),
                        "definition",
                        definition,
                        "changeNote",
                        textOrEmpty(changeNote)));
        return requiredVersionView(versionId);
    }

    @Transactional
    public AttrVersionView publish(UUID versionId, Long expectedVersion) {
        if (expectedVersion == null || expectedVersion < 0) {
            throw new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
        }
        VersionRow draft = requiredVersion(versionId, true);
        if (!"DRAFT".equals(draft.status()) || draft.version() != expectedVersion) {
            throw new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
        }
        TemplateRow template = requiredTemplate(draft.templateId(), true);
        validateDefinition(draft.definition());
        AttrActor actor = AttrActor.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (template.currentVersionId() != null) {
            jdbcTemplate.update(
                    """
                            update sys.attr_template_version
                            set status = 'RETIRED', updated_at = ?, updated_by = ?, version = version + 1
                            where id = ? and status = 'PUBLISHED'
                            """,
                    now,
                    actor.id(),
                    template.currentVersionId());
        }
        int changed =
                jdbcTemplate.update(
                        """
                                update sys.attr_template_version
                                set status = 'PUBLISHED', published_at = ?, published_by = ?,
                                    updated_at = ?, updated_by = ?, version = version + 1
                                where id = ? and status = 'DRAFT' and version = ?
                                """,
                        now,
                        actor.id(),
                        now,
                        actor.id(),
                        versionId,
                        expectedVersion);
        if (changed != 1) {
            throw new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
        }
        jdbcTemplate.update(
                "delete from sys.attr_field_index where template_version_id = ?", versionId);
        for (FieldIndexEntry field : definitionProcessor.fieldIndex(draft.definition())) {
            jdbcTemplate.update(
                    """
                            insert into sys.attr_field_index
                                (template_version_id, field_path, label, data_type, unit_code, dict_type,
                                 scope, searchable, listable, importable)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """,
                    versionId,
                    field.fieldPath(),
                    field.label(),
                    field.dataType(),
                    field.unitCode(),
                    field.dictType(),
                    field.scope(),
                    field.searchable(),
                    field.listable(),
                    field.importable());
        }
        jdbcTemplate.update(
                """
                        update sys.attr_template
                        set current_version_id = ?, updated_at = ?, updated_by = ?, version = version + 1
                        where id = ?
                        """,
                versionId,
                now,
                actor.id(),
                template.id());
        auditWriter.write(
                "ATTR_TEMPLATE_PUBLISH",
                "ATTR_TEMPLATE",
                template.id(),
                "已发布属性模板版本",
                Map.of(
                        "versionId",
                        versionId,
                        "versionNo",
                        draft.versionNo(),
                        "fieldCount",
                        definitionProcessor.fieldIndex(draft.definition()).size()));
        return requiredVersionView(versionId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TemplateVersionRef> templateFor(String targetKind, String targetRef) {
        Optional<TemplateVersionRef> exact =
                targetRef == null || targetRef.isBlank()
                        ? Optional.empty()
                        : findCurrentVersion(targetKind, targetRef);
        return exact.isPresent() ? exact : findCurrentVersion(targetKind, null);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasExactBinding(String targetKind, String targetRef) {
        if (targetRef == null || targetRef.isBlank()) return false;
        return Boolean.TRUE.equals(
                jdbcTemplate.queryForObject(
                        "select exists(select 1 from sys.attr_template where target_kind=? and target_ref=?)",
                        Boolean.class,
                        targetKind,
                        targetRef));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasApplicableBinding(String targetKind, String targetRef) {
        String ref = targetRef == null || targetRef.isBlank() ? null : targetRef;
        return Boolean.TRUE.equals(
                jdbcTemplate.queryForObject(
                        "select exists(select 1 from sys.attr_template where target_kind=? and (target_ref is null or target_ref=?))",
                        Boolean.class,
                        targetKind,
                        ref));
    }

    @Override
    @Transactional(readOnly = true)
    public ValidationResult validate(UUID templateVersionId, JsonNode attrs, boolean forUpdate) {
        return validateScope(templateVersionId, "FIELD", null, attrs, forUpdate);
    }

    @Transactional(readOnly = true)
    public ValidationResult validateScope(
            UUID templateVersionId,
            String scope,
            String scopeCode,
            JsonNode attrs,
            boolean forUpdate) {
        VersionRow version = requiredVersion(templateVersionId, false);
        try {
            return definitionProcessor.validateValues(
                    version.definition(), scope, scopeCode, attrs, forUpdate);
        } catch (IllegalArgumentException exception) {
            throw new BizException(AttrErrors.DEFINITION_INVALID, exception.getMessage());
        }
    }

    @Override
    @Transactional(readOnly = true)
    public JsonNode normalize(UUID templateVersionId, JsonNode attrs) {
        return normalizeScope(templateVersionId, "FIELD", null, attrs);
    }

    @Transactional(readOnly = true)
    public JsonNode normalizeScope(
            UUID templateVersionId, String scope, String scopeCode, JsonNode attrs) {
        VersionRow version = requiredVersion(templateVersionId, false);
        try {
            return definitionProcessor.normalize(version.definition(), scope, scopeCode, attrs);
        } catch (IllegalArgumentException exception) {
            throw new BizException(AttrErrors.DEFINITION_INVALID, exception.getMessage());
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<FieldIndexEntry> fields(String targetKind, String targetRefOrNull) {
        Optional<TemplateVersionRef> template = templateFor(targetKind, targetRefOrNull);
        if (template.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query(
                """
                        select field_path, label, data_type, unit_code, dict_type, scope,
                               searchable, listable, importable
                        from sys.attr_field_index
                        where template_version_id = ?
                        order by field_path
                        """,
                (rs, rowNum) ->
                        new FieldIndexEntry(
                                rs.getString("field_path"),
                                rs.getString("label"),
                                rs.getString("data_type"),
                                rs.getString("unit_code"),
                                rs.getString("dict_type"),
                                rs.getString("scope"),
                                rs.getBoolean("searchable"),
                                rs.getBoolean("listable"),
                                rs.getBoolean("importable")),
                template.get().versionId());
    }

    private Optional<TemplateVersionRef> findCurrentVersion(String targetKind, String targetRef) {
        List<TemplateVersionRef> values =
                jdbcTemplate.query(
                        """
                                select t.id as template_id, t.current_version_id, t.target_kind, t.target_ref,
                                       v.version_no, v.definition::text as definition
                                from sys.attr_template t
                                join sys.attr_template_version v on v.id = t.current_version_id
                                where t.target_kind = ? and t.target_ref is not distinct from ?
                                  and t.enabled = true and v.status = 'PUBLISHED'
                                """,
                        (rs, rowNum) ->
                                new TemplateVersionRef(
                                        rs.getObject("template_id", UUID.class),
                                        rs.getObject("current_version_id", UUID.class),
                                        rs.getInt("version_no"),
                                        rs.getString("target_kind"),
                                        rs.getString("target_ref"),
                                        readJson(rs.getString("definition"))),
                        targetKind,
                        targetRef);
        if (values.size() > 1) {
            throw new IllegalStateException("同一目标类型存在多个可用属性模板");
        }
        return values.stream().findFirst();
    }

    private AttrTemplateDetail detail(TemplateRow template) {
        return new AttrTemplateDetail(
                template.id(),
                template.code(),
                template.name(),
                template.targetKind(),
                template.targetRef(),
                template.currentVersionId(),
                template.description(),
                template.enabled(),
                template.version(),
                jdbcTemplate.query(
                        """
                                select id, template_id, version_no, status, definition::text as definition,
                                       change_note, published_at, published_by, version
                                from sys.attr_template_version
                                where template_id = ?
                                order by version_no
                                """,
                        (rs, rowNum) ->
                                new AttrVersionView(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("template_id", UUID.class),
                                        rs.getInt("version_no"),
                                        rs.getString("status"),
                                        readDefinition(rs.getString("definition")),
                                        rs.getString("change_note"),
                                        rs.getObject("published_at", OffsetDateTime.class),
                                        rs.getObject("published_by", UUID.class),
                                        rs.getLong("version")),
                        template.id()));
    }

    private TemplateRow requiredTemplate(UUID id, boolean lock) {
        String query =
                lock
                        ? """
                                select id, code, name, target_kind, target_ref, current_version_id,
                                       description, enabled, version
                                from sys.attr_template where id = ? for update
                                """
                        : """
                                select id, code, name, target_kind, target_ref, current_version_id,
                                       description, enabled, version
                                from sys.attr_template where id = ?
                                """;
        return jdbcTemplate.query(query, (rs, rowNum) -> mapTemplate(rs), id).stream()
                .findFirst()
                .orElseThrow(() -> new BizException(AttrErrors.TEMPLATE_NOT_FOUND));
    }

    private VersionRow requiredVersion(UUID id, boolean lock) {
        String query =
                lock
                        ? """
                                select id, template_id, version_no, status, definition::text as definition,
                                       change_note, published_at, published_by, version
                                from sys.attr_template_version where id = ? for update
                                """
                        : """
                                select id, template_id, version_no, status, definition::text as definition,
                                       change_note, published_at, published_by, version
                                from sys.attr_template_version where id = ?
                                """;
        return jdbcTemplate.query(query, (rs, rowNum) -> mapVersion(rs), id).stream()
                .findFirst()
                .orElseThrow(() -> new BizException(AttrErrors.VERSION_NOT_FOUND));
    }

    private AttrVersionView requiredVersionView(UUID id) {
        VersionRow row = requiredVersion(id, false);
        return new AttrVersionView(
                row.id(),
                row.templateId(),
                row.versionNo(),
                row.status(),
                toDefinitionMap(row.definition()),
                row.changeNote(),
                row.publishedAt(),
                row.publishedBy(),
                row.version());
    }

    private boolean hasDraft(UUID templateId) {
        return Boolean.TRUE.equals(
                jdbcTemplate.queryForObject(
                        "select exists(select 1 from sys.attr_template_version where template_id = ? and status = 'DRAFT')",
                        Boolean.class,
                        templateId));
    }

    private void validateDefinition(JsonNode definition) {
        List<String> errors = definitionProcessor.definitionErrors(definition);
        if (!errors.isEmpty()) {
            throw new BizException(AttrErrors.DEFINITION_INVALID, errors.get(0));
        }
    }

    private static void requireTemplateFields(
            String code, String name, String targetKind, String targetRef, String description) {
        if (code == null || code.isBlank() || code.length() > TEMPLATE_CODE_MAX_LENGTH) {
            throw new BizException(AttrErrors.DEFINITION_INVALID, "模板编码不能为空且长度不能超过 64");
        }
        if (name == null || name.isBlank() || name.length() > TEMPLATE_NAME_MAX_LENGTH) {
            throw new BizException(AttrErrors.DEFINITION_INVALID, "模板名称不能为空且长度不能超过 100");
        }
        if (targetKind == null
                || !List.of(
                                "EQUIP_CLASS",
                                "SE_REG",
                                "DOC_EXT",
                                "METER_CLASS",
                                "TICKET_TYPE",
                                "RECORD_TYPE")
                        .contains(targetKind)) {
            throw new BizException(AttrErrors.DEFINITION_INVALID, "目标类型无效");
        }
        if (targetRef != null
                && (targetRef.isBlank() || targetRef.length() > TARGET_REF_MAX_LENGTH)) {
            throw new BizException(AttrErrors.DEFINITION_INVALID, "目标编码不能为空且长度不能超过 64");
        }
        if (description != null && description.length() > TEMPLATE_DESCRIPTION_MAX_LENGTH) {
            throw new BizException(AttrErrors.DEFINITION_INVALID, "模板说明长度不能超过 300");
        }
    }

    private static TemplateRow mapTemplate(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new TemplateRow(
                rs.getObject("id", UUID.class),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("target_kind"),
                rs.getString("target_ref"),
                rs.getObject("current_version_id", UUID.class),
                rs.getString("description"),
                rs.getBoolean("enabled"),
                rs.getLong("version"));
    }

    private VersionRow mapVersion(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new VersionRow(
                rs.getObject("id", UUID.class),
                rs.getObject("template_id", UUID.class),
                rs.getInt("version_no"),
                rs.getString("status"),
                readJson(rs.getString("definition")),
                rs.getString("change_note"),
                rs.getObject("published_at", OffsetDateTime.class),
                rs.getObject("published_by", UUID.class),
                rs.getLong("version"));
    }

    private JsonNode readJson(String value) {
        try {
            return objectMapper.readTree(value);
        } catch (Exception exception) {
            throw new IllegalStateException("数据库属性模板定义不是有效 JSON", exception);
        }
    }

    private Map<String, Object> readDefinition(String value) {
        try {
            return objectMapper.readValue(value, DEFINITION_TYPE);
        } catch (Exception exception) {
            throw new IllegalStateException("属性模板定义格式无效", exception);
        }
    }

    private Map<String, Object> toDefinitionMap(JsonNode definition) {
        try {
            return objectMapper.readValue(definition.toString(), DEFINITION_TYPE);
        } catch (Exception exception) {
            throw new IllegalStateException("属性模板定义格式无效", exception);
        }
    }

    private String json(JsonNode value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new BizException(AttrErrors.DEFINITION_INVALID, "无法序列化");
        }
    }

    private static String textOrEmpty(String value) {
        return value == null ? "" : value;
    }

    private record TemplateRow(
            UUID id,
            String code,
            String name,
            String targetKind,
            String targetRef,
            UUID currentVersionId,
            String description,
            boolean enabled,
            long version) {}

    private record VersionRow(
            UUID id,
            UUID templateId,
            int versionNo,
            String status,
            JsonNode definition,
            String changeNote,
            OffsetDateTime publishedAt,
            UUID publishedBy,
            long version) {}
}
