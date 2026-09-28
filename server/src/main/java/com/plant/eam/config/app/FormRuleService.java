package com.plant.eam.config.app;

import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.EffectiveForm;
import com.plant.eam.config.api.EffectiveFormField;
import com.plant.eam.config.api.FormDef;
import com.plant.eam.config.api.FormFieldConfig;
import com.plant.eam.config.api.FormFieldDef;
import com.plant.eam.config.api.FormRuleApi;
import com.plant.eam.config.api.FormValidationResult;
import com.plant.eam.config.domain.ConfigErrors;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FormRuleService implements FormRuleApi {

    private static final Set<String> CHANNELS = Set.of("WEB", "MOBILE");
    private static final Set<String> DEFAULT_SOURCES =
            Set.of(
                    "CURRENT_USER",
                    "CURRENT_ORG",
                    "SCANNED_OBJECT",
                    "LAST_VALUE",
                    "TASK_CONTEXT",
                    "NONE");

    private final JdbcTemplate jdbcTemplate;
    private final List<FormDef> definitions;
    private final Map<String, FormDef> definitionsByCode;
    private final Clock clock;
    private final Ids ids;
    private final ConfigAuditWriter auditWriter;

    public FormRuleService(
            JdbcTemplate jdbcTemplate,
            List<FormDef> definitions,
            Clock clock,
            Ids ids,
            ConfigAuditWriter auditWriter) {
        this.jdbcTemplate = jdbcTemplate;
        this.definitions =
                definitions.stream()
                        .sorted((left, right) -> left.code().compareTo(right.code()))
                        .toList();
        this.definitionsByCode = new HashMap<>();
        for (FormDef definition : this.definitions) {
            if (definitionsByCode.putIfAbsent(definition.code(), definition) != null) {
                throw new IllegalStateException("重复的表单声明：" + definition.code());
            }
            Set<String> keys = new HashSet<>();
            for (FormFieldDef field : definition.fields()) {
                if (!keys.add(field.key())) {
                    throw new IllegalStateException(
                            "表单字段编码重复：" + definition.code() + "/" + field.key());
                }
                if (field.requiredLocked() && !field.required()) {
                    throw new IllegalStateException("锁定必填字段声明必须为必填：" + field.key());
                }
                if (!DEFAULT_SOURCES.containsAll(field.defaultSources())) {
                    throw new IllegalStateException("表单声明包含无效默认值来源：" + field.key());
                }
            }
        }
        this.clock = clock;
        this.ids = ids;
        this.auditWriter = auditWriter;
    }

    @Transactional(readOnly = true)
    public List<FormDef> forms() {
        return definitions;
    }

    @Transactional(readOnly = true)
    public List<FormFieldConfig> fields(String formCode) {
        FormDef definition = definition(formCode);
        Map<String, StoredField> stored = stored(formCode);
        List<FormFieldConfig> result = new ArrayList<>();
        for (int index = 0; index < definition.fields().size(); index++) {
            FormFieldDef field = definition.fields().get(index);
            StoredField value = stored.get(field.key());
            result.add(toConfig(field, value, index));
        }
        return result.stream()
                .sorted(
                        java.util.Comparator.comparingInt(FormFieldConfig::sort)
                                .thenComparing(FormFieldConfig::fieldKey))
                .toList();
    }

    @Transactional
    public List<FormFieldConfig> updateFields(String formCode, List<FormFieldConfig> fields) {
        FormDef definition = definition(formCode);
        if (fields == null || fields.size() != definition.fields().size()) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "必须提交表单声明的全部字段");
        }
        Map<String, FormFieldDef> declarations = new HashMap<>();
        definition.fields().forEach(field -> declarations.put(field.key(), field));
        Set<String> received = new HashSet<>();
        Map<String, StoredField> current = stored(formCode);
        ConfigActor actor = ConfigActor.current();
        OffsetDateTime now = OffsetDateTime.now(clock);

        for (FormFieldConfig request : fields) {
            if (!received.add(request.fieldKey())) {
                throw new BizException(
                        ConfigErrors.CONFIGURATION_INVALID, "表单字段重复：" + request.fieldKey());
            }
            FormFieldDef field = declarations.get(request.fieldKey());
            if (field == null) {
                throw new BizException(
                        ConfigErrors.CONFIGURATION_INVALID, "表单字段未声明：" + request.fieldKey());
            }
            validateConfig(field, request);
            StoredField old = current.get(field.key());
            if (old == null) {
                jdbcTemplate.update(
                        "insert into sys.cfg_form_field (id, created_at, created_by, updated_at, updated_by, version, form_code, field_key, label, visible_web, visible_mobile, required_web, required_mobile, default_source, help_text, sort) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        ids.newId(),
                        now,
                        actor.id(),
                        now,
                        actor.id(),
                        formCode,
                        request.fieldKey(),
                        request.label(),
                        request.visibleWeb(),
                        request.visibleMobile(),
                        request.requiredWeb(),
                        request.requiredMobile(),
                        request.defaultSource(),
                        request.helpText(),
                        request.sort());
            } else {
                if (request.version() == null) {
                    throw new BizException(
                            ConfigErrors.CONFIGURATION_INVALID, "缺少表单字段版本号：" + field.key());
                }
                int updated =
                        jdbcTemplate.update(
                                "update sys.cfg_form_field set label = ?, visible_web = ?, visible_mobile = ?, required_web = ?, required_mobile = ?, default_source = ?, help_text = ?, sort = ?, updated_at = ?, updated_by = ?, version = version + 1 where form_code = ? and field_key = ? and version = ?",
                                request.label(),
                                request.visibleWeb(),
                                request.visibleMobile(),
                                request.requiredWeb(),
                                request.requiredMobile(),
                                request.defaultSource(),
                                request.helpText(),
                                request.sort(),
                                now,
                                actor.id(),
                                formCode,
                                request.fieldKey(),
                                request.version());
                if (updated != 1) {
                    throw new BizException(ConfigErrors.CONFIGURATION_CONFLICT, field.key());
                }
            }
        }
        auditWriter.write(
                "config.form.update",
                "CFG_FORM",
                null,
                "已修改表单字段配置",
                Map.of("formCode", formCode, "fieldCount", fields.size()));
        return fields(formCode);
    }

    @Override
    @Transactional(readOnly = true)
    public EffectiveForm effective(String formCode, String channel) {
        if (!CHANNELS.contains(channel)) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "表单通道无效");
        }
        FormDef definition = definition(formCode);
        Map<String, StoredField> stored = stored(formCode);
        List<EffectiveFormField> effective = new ArrayList<>();
        for (int index = 0; index < definition.fields().size(); index++) {
            FormFieldDef declared = definition.fields().get(index);
            EffectiveFormField field = toEffective(declared, stored.get(declared.key()), index);
            boolean visible = "WEB".equals(channel) ? field.visibleWeb() : field.visibleMobile();
            if (visible) {
                effective.add(field);
            }
        }
        effective.sort(
                java.util.Comparator.comparingInt(EffectiveFormField::sort)
                        .thenComparing(EffectiveFormField::fieldKey));
        return new EffectiveForm(formCode, definition.docType(), channel, effective);
    }

    @Override
    @Transactional(readOnly = true)
    public FormValidationResult validate(String formCode, String channel, Map<String, ?> payload) {
        EffectiveForm effective = effective(formCode, channel);
        Map<String, String> errors = new HashMap<>();
        Map<String, ?> values = payload == null ? Map.of() : payload;
        for (EffectiveFormField field : effective.fields()) {
            boolean required = "WEB".equals(channel) ? field.requiredWeb() : field.requiredMobile();
            if (required && empty(values.get(field.fieldKey()))) {
                errors.put(field.fieldKey(), "此字段为必填项");
            }
        }
        return new FormValidationResult(errors.isEmpty(), errors);
    }

    private void validateConfig(FormFieldDef declaration, FormFieldConfig request) {
        if (declaration.requiredLocked()
                && (!request.requiredWeb()
                        || (declaration.mobileAllowed() && !request.requiredMobile()))) {
            throw new BizException(
                    ConfigErrors.BUILTIN_CONFIGURATION_IMMUTABLE, declaration.key() + " 必须保持必填");
        }
        if (!declaration.mobileAllowed() && (request.visibleMobile() || request.requiredMobile())) {
            throw new BizException(
                    ConfigErrors.CONFIGURATION_INVALID, declaration.key() + " 不允许在移动端配置");
        }
        if (request.requiredWeb() && !request.visibleWeb()) {
            throw new BizException(
                    ConfigErrors.CONFIGURATION_INVALID, declaration.key() + " Web 隐藏字段不能必填");
        }
        if (request.requiredMobile() && !request.visibleMobile()) {
            throw new BizException(
                    ConfigErrors.CONFIGURATION_INVALID, declaration.key() + " 移动端隐藏字段不能必填");
        }
        // hardcode-ok: P3 sys.cfg_form_field.label varchar(50) storage limit.
        if (request.label() != null && request.label().length() > 50) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "表单标签不能超过 50 个字符");
        }
        // hardcode-ok: P3 sys.cfg_form_field.help_text varchar(200) storage limit.
        if (request.helpText() != null && request.helpText().length() > 200) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "表单帮助不能超过 200 个字符");
        }
        if (request.defaultSource() != null
                && !declaration.defaultSources().contains(request.defaultSource())) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "表单字段默认值来源未声明");
        }
    }

    private Map<String, StoredField> stored(String formCode) {
        List<StoredField> rows =
                jdbcTemplate.query(
                        "select id, field_key, label, visible_web, visible_mobile, required_web, required_mobile, default_source, help_text, sort, version from sys.cfg_form_field where form_code = ?",
                        (rs, rowNum) ->
                                new StoredField(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("field_key"),
                                        rs.getString("label"),
                                        rs.getBoolean("visible_web"),
                                        rs.getBoolean("visible_mobile"),
                                        rs.getBoolean("required_web"),
                                        rs.getBoolean("required_mobile"),
                                        rs.getString("default_source"),
                                        rs.getString("help_text"),
                                        rs.getInt("sort"),
                                        rs.getLong("version")),
                        formCode);
        Map<String, StoredField> result = new HashMap<>();
        rows.forEach(row -> result.put(row.key(), row));
        return result;
    }

    private FormFieldConfig toConfig(FormFieldDef field, StoredField stored, int index) {
        EffectiveFormField effective = toEffective(field, stored, index);
        return new FormFieldConfig(
                effective.fieldKey(),
                effective.label(),
                effective.visibleWeb(),
                effective.visibleMobile(),
                effective.requiredWeb(),
                effective.requiredMobile(),
                effective.defaultSource(),
                effective.helpText(),
                effective.sort(),
                stored == null ? null : stored.version());
    }

    private EffectiveFormField toEffective(FormFieldDef field, StoredField stored, int index) {
        boolean visibleMobile = field.mobileAllowed();
        boolean requiredMobile = field.required() && field.mobileAllowed();
        boolean visibleWeb = true;
        boolean requiredWeb = field.required();
        String defaultSource =
                field.defaultSources().isEmpty() ? "NONE" : field.defaultSources().getFirst();
        String label = field.label();
        String help = null;
        int sort = index;
        if (stored != null) {
            visibleWeb = stored.visibleWeb();
            visibleMobile = stored.visibleMobile();
            requiredWeb = stored.requiredWeb();
            requiredMobile = stored.requiredMobile();
            defaultSource = stored.defaultSource();
            label = stored.label() == null ? field.label() : stored.label();
            help = stored.helpText();
            sort = stored.sort();
        }
        if (field.requiredLocked()) {
            requiredWeb = true;
            requiredMobile = field.mobileAllowed();
        }
        if (!field.mobileAllowed()) {
            visibleMobile = false;
            requiredMobile = false;
        }
        return new EffectiveFormField(
                field.key(),
                label,
                visibleWeb,
                visibleMobile,
                requiredWeb,
                requiredMobile,
                field.mobileAllowed(),
                field.requiredLocked(),
                defaultSource,
                help,
                sort);
    }

    private FormDef definition(String formCode) {
        FormDef definition = definitionsByCode.get(formCode);
        if (definition == null) {
            throw new BizException(ConfigErrors.CONFIGURATION_NOT_FOUND, formCode);
        }
        return definition;
    }

    private static boolean empty(Object value) {
        return value == null || (value instanceof String text && text.isBlank());
    }

    private record StoredField(
            UUID id,
            String key,
            String label,
            boolean visibleWeb,
            boolean visibleMobile,
            boolean requiredWeb,
            boolean requiredMobile,
            String defaultSource,
            String helpText,
            int sort,
            long version) {}
}
