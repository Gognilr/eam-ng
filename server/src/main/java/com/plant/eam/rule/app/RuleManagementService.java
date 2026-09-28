package com.plant.eam.rule.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleRuleOutputDef;
import com.plant.eam.common.module.ModuleRuleSetTypeDef;
import com.plant.eam.common.module.RuleHitPolicy;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.rule.api.Decision;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.rule.api.HistoricalFactProvider;
import com.plant.eam.rule.api.RuleDecisionView;
import com.plant.eam.rule.api.RuleRowView;
import com.plant.eam.rule.api.RuleSetDetail;
import com.plant.eam.rule.api.RuleVersionValidationView;
import com.plant.eam.rule.api.RuleVersionView;
import com.plant.eam.rule.domain.RuleErrors;
import com.plant.eam.rule.domain.RuleRowDefinition;
import com.plant.eam.rule.domain.RuleSetValidator;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 规则集版本维护、校验、试算和决策查询。 */
@Service
public class RuleManagementService {

    private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {};

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Ids ids;
    private final Clock clock;
    private final CurrentUserApi currentUserApi;
    private final AuditApi auditApi;
    private final DataScopeChecker dataScopeChecker;
    private final ConditionTreeEvaluator conditionEvaluator;
    private final RuleEngineService ruleEngineService;
    private final RuleSetTypeCatalog typeCatalog;
    private final Map<String, HistoricalFactProvider> providers;
    private final RuleSetValidator setValidator = new RuleSetValidator();
    private final RuleOutputValidator outputValidator = new RuleOutputValidator();

    public RuleManagementService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            Ids ids,
            Clock clock,
            CurrentUserApi currentUserApi,
            AuditApi auditApi,
            DataScopeChecker dataScopeChecker,
            ConditionTreeEvaluator conditionEvaluator,
            RuleEngineService ruleEngineService,
            RuleSetTypeCatalog typeCatalog,
            List<HistoricalFactProvider> providers) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.ids = ids;
        this.clock = clock;
        this.currentUserApi = currentUserApi;
        this.auditApi = auditApi;
        this.dataScopeChecker = dataScopeChecker;
        this.conditionEvaluator = conditionEvaluator;
        this.ruleEngineService = ruleEngineService;
        this.typeCatalog = typeCatalog;
        Map<String, HistoricalFactProvider> registered = new LinkedHashMap<>();
        for (HistoricalFactProvider provider : providers)
            registered.put(provider.docType(), provider);
        this.providers = Map.copyOf(registered);
    }

    public List<ModuleRuleSetTypeDef> types() {
        return typeCatalog.all();
    }

    @Transactional(readOnly = true)
    public RuleSetDetail detail(String typeCode) {
        ModuleRuleSetTypeDef type = typeCatalog.require(typeCode);
        List<RuleSetHeader> headers =
                jdbcTemplate.query(
                        "select id, type_code, name, description, current_version_id from sys.rule_set where type_code = ?",
                        (rs, rowNum) ->
                                new RuleSetHeader(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("type_code"),
                                        rs.getString("name"),
                                        rs.getString("description"),
                                        rs.getObject("current_version_id", UUID.class)),
                        typeCode);
        if (headers.isEmpty()) {
            return new RuleSetDetail(null, typeCode, type.name(), null, null, List.of());
        }
        RuleSetHeader header = headers.getFirst();
        List<UUID> versions =
                jdbcTemplate.query(
                        "select id from sys.rule_set_version where rule_set_id = ? order by version_no desc",
                        (rs, rowNum) -> rs.getObject("id", UUID.class),
                        header.id());
        return new RuleSetDetail(
                header.id(),
                header.typeCode(),
                header.name(),
                header.description(),
                header.currentVersionId(),
                versions.stream().map(this::version).toList());
    }

    @Transactional
    public RuleVersionView createDraft(String typeCode, String changeNote) {
        ModuleRuleSetTypeDef type = typeCatalog.require(typeCode);
        requireTextLimit(changeNote, 500, "版本说明不能超过 500 个字符");
        List<UUID> existing =
                jdbcTemplate.query(
                        "select id from sys.rule_set where type_code = ? for update",
                        (rs, rowNum) -> rs.getObject("id", UUID.class),
                        typeCode);
        UUID ruleSetId;
        UUID currentVersionId;
        if (existing.isEmpty()) {
            ruleSetId = ids.newId();
            currentVersionId = null;
            OffsetDateTime now = OffsetDateTime.now(clock);
            CurrentUser actor = currentUserApi.current();
            try {
                jdbcTemplate.update(
                        "insert into sys.rule_set (id, created_at, created_by, updated_at, updated_by, version, type_code, name) values (?, ?, ?, ?, ?, 0, ?, ?)",
                        ruleSetId,
                        now,
                        actor.id(),
                        now,
                        actor.id(),
                        typeCode,
                        type.name());
            } catch (DataIntegrityViolationException exception) {
                throw new BizException(RuleErrors.DRAFT_IMMUTABLE);
            }
        } else {
            ruleSetId = existing.getFirst();
            currentVersionId =
                    jdbcTemplate.queryForObject(
                            "select current_version_id from sys.rule_set where id = ?",
                            UUID.class,
                            ruleSetId);
        }
        if (currentVersionId == null) {
            Boolean hasDraft =
                    jdbcTemplate.queryForObject(
                            "select exists(select 1 from sys.rule_set_version where rule_set_id = ? and status = 'DRAFT')",
                            Boolean.class,
                            ruleSetId);
            if (Boolean.TRUE.equals(hasDraft)) throw new BizException(RuleErrors.DRAFT_IMMUTABLE);
        }
        int versionNo =
                jdbcTemplate.queryForObject(
                        "select coalesce(max(version_no), 0) + 1 from sys.rule_set_version where rule_set_id = ?",
                        Integer.class,
                        ruleSetId);
        SourceVersion source = currentVersionId == null ? null : source(currentVersionId);
        RuleHitPolicy policy =
                source == null
                        ? type.defaultHitPolicy()
                        : RuleHitPolicy.valueOf(source.hitPolicy());
        CurrentUser actor = currentUserApi.current();
        UUID versionId = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.rule_set_version (id, created_at, created_by, updated_at, updated_by, version, rule_set_id, version_no, status, hit_policy, change_note) values (?, ?, ?, ?, ?, 0, ?, ?, 'DRAFT', ?, ?)",
                versionId,
                now,
                actor.id(),
                now,
                actor.id(),
                ruleSetId,
                versionNo,
                policy.name(),
                changeNote);
        if (source != null) copyRows(source.id(), versionId, actor.id(), now);
        audit(
                "RULE_VERSION_CREATE",
                "RULE_SET",
                ruleSetId,
                "已创建规则集草稿版本",
                Map.of("typeCode", typeCode, "versionId", versionId, "versionNo", versionNo));
        return version(versionId);
    }

    @Transactional
    public RuleVersionView updateDraft(UUID versionId, UpdateCommand command) {
        if (command.version() < 0 || command.hitPolicy() == null || command.rows() == null) {
            throw new BizException(RuleErrors.DRAFT_IMMUTABLE);
        }
        VersionHeader current = requiredVersion(versionId, true);
        if (!"DRAFT".equals(current.status()) || current.version() != command.version()) {
            throw new BizException(RuleErrors.DRAFT_IMMUTABLE);
        }
        ModuleRuleSetTypeDef type = typeCatalog.require(current.typeCode());
        if (!type.allowedHitPolicies().contains(command.hitPolicy())) {
            throw new BizException(RuleErrors.OUTPUT_INVALID, "模块未允许该命中策略");
        }
        requireTextLimit(command.changeNote(), 500, "版本说明不能超过 500 个字符");
        validateRows(command.rows(), type);
        CurrentUser actor = currentUserApi.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        int changed =
                jdbcTemplate.update(
                        "update sys.rule_set_version set hit_policy = ?, change_note = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'DRAFT' and version = ?",
                        command.hitPolicy().name(),
                        command.changeNote(),
                        now,
                        actor.id(),
                        versionId,
                        command.version());
        if (changed != 1) throw new BizException(RuleErrors.DRAFT_IMMUTABLE);

        List<UUID> existingRowIds =
                jdbcTemplate.query(
                        "select id from sys.rule_row where version_id = ? and deleted_at is null for update",
                        (rs, rowNum) -> rs.getObject("id", UUID.class),
                        versionId);
        Set<UUID> retainedRowIds = new HashSet<>();
        for (RuleRowCommand row : command.rows()) {
            if (row.id() == null) {
                insertRow(versionId, row, actor.id(), now);
                continue;
            }
            if (!existingRowIds.contains(row.id())) {
                throw new BizException(RuleErrors.DRAFT_IMMUTABLE);
            }
            retainedRowIds.add(row.id());
            updateRow(versionId, row, actor.id(), now);
        }
        for (UUID existingRowId : existingRowIds) {
            if (!retainedRowIds.contains(existingRowId)) {
                jdbcTemplate.update(
                        "update sys.rule_row set deleted_at = ?, deleted_by = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version_id = ? and deleted_at is null",
                        now,
                        actor.id(),
                        now,
                        actor.id(),
                        existingRowId,
                        versionId);
            }
        }
        audit(
                "RULE_VERSION_UPDATE",
                "RULE_SET",
                current.ruleSetId(),
                "已修改规则集草稿",
                Map.of(
                        "versionId",
                        versionId,
                        "versionNo",
                        current.versionNo(),
                        "rowCount",
                        command.rows().size()));
        return version(versionId);
    }

    @Transactional(readOnly = true)
    public RuleVersionValidationView validateVersion(UUID versionId) {
        VersionHeader header = requiredVersion(versionId, false);
        if (!"DRAFT".equals(header.status())) throw new BizException(RuleErrors.DRAFT_IMMUTABLE);
        validateVersionContent(header);
        return new RuleVersionValidationView(true, List.of());
    }

    @Transactional
    public RuleVersionView publish(UUID versionId, PublishCommand command) {
        if (command.version() < 0) throw new BizException(RuleErrors.DRAFT_IMMUTABLE);
        VersionHeader draft = requiredVersion(versionId, true);
        if (!"DRAFT".equals(draft.status()) || draft.version() != command.version()) {
            throw new BizException(RuleErrors.DRAFT_IMMUTABLE);
        }
        RuleSetHeader set = requiredSet(draft.ruleSetId(), true);
        ModuleRuleSetTypeDef type = typeCatalog.require(draft.typeCode());
        validateVersionContent(draft);
        if (command.changeNote() == null
                || command.changeNote().isBlank()
                || command.changeNote().length()
                        > 500) { // hardcode-ok: P2 change_note 列定义为 varchar(500)
            throw new BizException(RuleErrors.OUTPUT_INVALID, "发布说明必填且不能超过 500 个字符");
        }
        CurrentUser actor = currentUserApi.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        OffsetDateTime effectiveFrom =
                command.effectiveFrom() == null ? now : command.effectiveFrom();
        Boolean duplicateEffectiveTime =
                jdbcTemplate.queryForObject(
                        "select exists(select 1 from sys.rule_set_version where rule_set_id = ? and status = 'PUBLISHED' and effective_from = ?)",
                        Boolean.class,
                        set.id(),
                        effectiveFrom);
        if (Boolean.TRUE.equals(duplicateEffectiveTime)) {
            throw new BizException(RuleErrors.DRAFT_IMMUTABLE);
        }
        int changed =
                jdbcTemplate.update(
                        "update sys.rule_set_version set status = 'PUBLISHED', effective_from = ?, published_at = ?, published_by = ?, change_note = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'DRAFT' and version = ?",
                        effectiveFrom,
                        now,
                        actor.id(),
                        command.changeNote(),
                        now,
                        actor.id(),
                        versionId,
                        command.version());
        if (changed != 1) throw new BizException(RuleErrors.DRAFT_IMMUTABLE);
        if (!effectiveFrom.isAfter(now)) {
            if (set.currentVersionId() != null) {
                jdbcTemplate.update(
                        "update sys.rule_set_version set status = 'RETIRED', updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'PUBLISHED'",
                        now,
                        actor.id(),
                        set.currentVersionId());
            }
            jdbcTemplate.update(
                    "update sys.rule_set set current_version_id = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ?",
                    versionId,
                    now,
                    actor.id(),
                    set.id());
        }
        audit(
                "RULE_VERSION_PUBLISH",
                "RULE_SET",
                set.id(),
                "已发布规则集版本",
                Map.of(
                        "typeCode",
                        type.code(),
                        "versionId",
                        versionId,
                        "effectiveFrom",
                        effectiveFrom,
                        "changeNote",
                        command.changeNote()));
        return version(versionId);
    }

    @Transactional(readOnly = true)
    public Decision simulate(UUID versionId, Map<String, Object> factValues, UUID docId) {
        VersionHeader draft = requiredVersion(versionId, false);
        if (!"DRAFT".equals(draft.status())) throw new BizException(RuleErrors.DRAFT_IMMUTABLE);
        Facts facts;
        if (docId == null) {
            facts = new Facts(factValues == null ? Map.of() : factValues);
        } else {
            if (factValues != null && !factValues.isEmpty()) {
                throw new BizException(RuleErrors.OUTPUT_INVALID, "事实与单据编号只能选一种");
            }
            ModuleRuleSetTypeDef type = typeCatalog.require(draft.typeCode());
            HistoricalFactProvider provider = providers.get(type.docType());
            if (provider == null) throw new BizException(RuleErrors.SIMULATION_FAILED);
            facts =
                    provider.load(currentUserApi.current().id(), docId)
                            .map(com.plant.eam.rule.api.HistoricalFact::facts)
                            .orElseThrow(() -> new BizException(RuleErrors.RULE_SET_NOT_FOUND));
        }
        return ruleEngineService.evaluateDraft(draft.typeCode(), versionId, facts);
    }

    @Transactional(readOnly = true)
    public List<RuleDecisionView> decisions(String docType, UUID docId) {
        dataScopeChecker.requireRead(docType, docId);
        return jdbcTemplate.query(
                "select id, rule_type_code, version_id, matched_row_ids, outputs::text as outputs, facts_digest::text as facts_digest, evaluated_at from sys.rule_decision_log where doc_type = ? and doc_id = ? order by evaluated_at desc, id desc",
                (rs, rowNum) ->
                        new RuleDecisionView(
                                rs.getObject("id", UUID.class),
                                rs.getString("rule_type_code"),
                                rs.getObject("version_id", UUID.class),
                                uuidArray(rs.getArray("matched_row_ids")),
                                readMap(rs.getString("outputs")),
                                readMap(rs.getString("facts_digest")),
                                rs.getObject("evaluated_at", OffsetDateTime.class)),
                docType,
                docId);
    }

    private void validateVersionContent(VersionHeader header) {
        ModuleRuleSetTypeDef type = typeCatalog.require(header.typeCode());
        List<RuleRowView> rows = rows(header.id());
        if (rows.isEmpty()) throw new BizException(RuleErrors.CONDITION_INVALID, "规则集必须包含兜底行");
        List<RuleRowDefinition> definitions = new ArrayList<>();
        for (RuleRowView row : rows) {
            conditionEvaluator.validate(row.condition(), type.facts());
            outputValidator.validate(row.outputs(), type.outputs());
            definitions.add(
                    new RuleRowDefinition(
                            row.id(), row.sequence(), readMapNode(row.condition()), row.outputs()));
        }
        try {
            setValidator.requireFallback(
                    definitions,
                    type.outputs().stream()
                            .filter(ModuleRuleOutputDef::required)
                            .map(ModuleRuleOutputDef::key)
                            .toList());
        } catch (IllegalArgumentException exception) {
            throw new BizException(RuleErrors.CONDITION_INVALID, exception.getMessage());
        }
    }

    private void validateRows(List<RuleRowCommand> rows, ModuleRuleSetTypeDef type) {
        int priorSequence = 0;
        Set<UUID> rowIds = new HashSet<>();
        for (RuleRowCommand row : rows) {
            if (row.sequence() == null
                    || row.sequence() <= priorSequence
                    || row.condition() == null
                    || !row.condition().isObject()
                    || row.outputs() == null
                    || row.id() != null && !rowIds.add(row.id())) {
                throw new BizException(RuleErrors.CONDITION_INVALID, "规则行序号、条件或输出无效");
            }
            if (row.name() != null
                    && row.name().length() > 100) { // hardcode-ok: P2 规则行名称列定义为 varchar(100)
                throw new BizException(RuleErrors.CONDITION_INVALID, "规则行名称不能超过 100 个字符");
            }
            if (row.remark() != null
                    && row.remark().length() > 300) { // hardcode-ok: P2 规则行备注列定义为 varchar(300)
                throw new BizException(RuleErrors.CONDITION_INVALID, "规则行备注不能超过 300 个字符");
            }
            conditionEvaluator.validate(row.condition(), type.facts());
            outputValidator.validate(row.outputs(), type.outputs());
            priorSequence = row.sequence();
        }
    }

    private void insertRow(UUID versionId, RuleRowCommand row, UUID actorId, OffsetDateTime now) {
        jdbcTemplate.update(
                "insert into sys.rule_row (id, created_at, created_by, updated_at, updated_by, version, version_id, seq, name, condition, outputs, enabled, remark) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?)",
                ids.newId(),
                now,
                actorId,
                now,
                actorId,
                versionId,
                row.sequence(),
                row.name(),
                writeJson(row.condition()),
                writeJson(row.outputs()),
                row.enabled() == null || row.enabled(),
                row.remark());
    }

    private void updateRow(UUID versionId, RuleRowCommand row, UUID actorId, OffsetDateTime now) {
        int changed =
                jdbcTemplate.update(
                        "update sys.rule_row set seq = ?, name = ?, condition = ?::jsonb, outputs = ?::jsonb, enabled = ?, remark = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version_id = ? and deleted_at is null",
                        row.sequence(),
                        row.name(),
                        writeJson(row.condition()),
                        writeJson(row.outputs()),
                        row.enabled() == null || row.enabled(),
                        row.remark(),
                        now,
                        actorId,
                        row.id(),
                        versionId);
        if (changed != 1) throw new BizException(RuleErrors.DRAFT_IMMUTABLE);
    }

    private void copyRows(
            UUID sourceVersionId, UUID targetVersionId, UUID actorId, OffsetDateTime now) {
        for (RuleRowView row : rows(sourceVersionId)) {
            insertRow(
                    targetVersionId,
                    new RuleRowCommand(
                            null,
                            row.sequence(),
                            row.name(),
                            row.condition(),
                            row.outputs(),
                            row.enabled(),
                            row.remark()),
                    actorId,
                    now);
        }
    }

    private List<RuleRowView> rows(UUID versionId) {
        return jdbcTemplate.query(
                "select id, seq, name, condition::text as condition, outputs::text as outputs, enabled, remark from sys.rule_row where version_id = ? and deleted_at is null order by seq",
                (rs, rowNum) ->
                        new RuleRowView(
                                rs.getObject("id", UUID.class),
                                rs.getInt("seq"),
                                rs.getString("name"),
                                readJson(rs.getString("condition")),
                                readMap(rs.getString("outputs")),
                                rs.getBoolean("enabled"),
                                rs.getString("remark")),
                versionId);
    }

    private RuleVersionView version(UUID versionId) {
        VersionHeader header = requiredVersion(versionId, false);
        return new RuleVersionView(
                header.id(),
                header.ruleSetId(),
                header.versionNo(),
                header.status(),
                header.hitPolicy(),
                header.effectiveFrom(),
                header.publishedAt(),
                header.publishedBy(),
                header.changeNote(),
                header.version(),
                rows(versionId));
    }

    private SourceVersion source(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, hit_policy from sys.rule_set_version where id = ? and status in ('PUBLISHED', 'RETIRED')",
                        (rs, rowNum) ->
                                new SourceVersion(
                                        rs.getObject("id", UUID.class), rs.getString("hit_policy")),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(RuleErrors.VERSION_UNAVAILABLE, id));
    }

    private VersionHeader requiredVersion(UUID id, boolean lock) {
        String sql =
                lock
                        ? "select v.id, v.rule_set_id, s.type_code, v.version_no, v.status, v.hit_policy, v.effective_from, v.published_at, v.published_by, v.change_note, v.version from sys.rule_set_version v join sys.rule_set s on s.id = v.rule_set_id where v.id = ? for update of v"
                        : "select v.id, v.rule_set_id, s.type_code, v.version_no, v.status, v.hit_policy, v.effective_from, v.published_at, v.published_by, v.change_note, v.version from sys.rule_set_version v join sys.rule_set s on s.id = v.rule_set_id where v.id = ?";
        return jdbcTemplate.query(sql, (rs, rowNum) -> mapVersion(rs), id).stream()
                .findFirst()
                .orElseThrow(() -> new BizException(RuleErrors.RULE_SET_NOT_FOUND));
    }

    private RuleSetHeader requiredSet(UUID id, boolean lock) {
        String sql =
                lock
                        ? "select id, type_code, name, description, current_version_id from sys.rule_set where id = ? for update"
                        : "select id, type_code, name, description, current_version_id from sys.rule_set where id = ?";
        return jdbcTemplate.query(sql, (rs, rowNum) -> mapSet(rs), id).stream()
                .findFirst()
                .orElseThrow(() -> new BizException(RuleErrors.RULE_SET_NOT_FOUND));
    }

    private RuleSetHeader mapSet(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new RuleSetHeader(
                rs.getObject("id", UUID.class),
                rs.getString("type_code"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getObject("current_version_id", UUID.class));
    }

    private VersionHeader mapVersion(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new VersionHeader(
                rs.getObject("id", UUID.class),
                rs.getObject("rule_set_id", UUID.class),
                rs.getString("type_code"),
                rs.getInt("version_no"),
                rs.getString("status"),
                rs.getString("hit_policy"),
                rs.getObject("effective_from", OffsetDateTime.class),
                rs.getObject("published_at", OffsetDateTime.class),
                rs.getObject("published_by", UUID.class),
                rs.getString("change_note"),
                rs.getLong("version"));
    }

    private Map<String, Object> readMapNode(JsonNode value) {
        try {
            return objectMapper.readValue(value.toString(), JSON_OBJECT);
        } catch (Exception exception) {
            throw new BizException(RuleErrors.CONDITION_INVALID, "规则条件 JSON 无效");
        }
    }

    private JsonNode readJson(String value) {
        try {
            return objectMapper.readTree(value);
        } catch (Exception exception) {
            throw new BizException(RuleErrors.EVALUATION_DATA_INVALID);
        }
    }

    private Map<String, Object> readMap(String value) {
        try {
            return objectMapper.readValue(value, JSON_OBJECT);
        } catch (Exception exception) {
            throw new BizException(RuleErrors.EVALUATION_DATA_INVALID);
        }
    }

    private List<UUID> uuidArray(java.sql.Array array) throws java.sql.SQLException {
        Object[] values = (Object[]) array.getArray();
        List<UUID> result = new ArrayList<>(values.length);
        for (Object value : values)
            result.add(value instanceof UUID uuid ? uuid : UUID.fromString(value.toString()));
        return List.copyOf(result);
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new BizException(RuleErrors.EVALUATION_DATA_INVALID);
        }
    }

    private void audit(
            String action, String docType, UUID docId, String summary, Map<String, Object> detail) {
        CurrentUser actor = currentUserApi.current();
        auditApi.log(
                new AuditCommand(
                        "CONFIG",
                        action,
                        "rule",
                        docType,
                        docId,
                        actor.id(),
                        actor.username(),
                        summary,
                        detail));
    }

    private void requireTextLimit(String value, int maxLength, String error) {
        if (value != null && value.length() > maxLength) {
            throw new BizException(RuleErrors.OUTPUT_INVALID, error);
        }
    }

    public record RuleRowCommand(
            UUID id,
            Integer sequence,
            String name,
            JsonNode condition,
            Map<String, Object> outputs,
            Boolean enabled,
            String remark) {}

    public record UpdateCommand(
            RuleHitPolicy hitPolicy, List<RuleRowCommand> rows, String changeNote, long version) {}

    public record PublishCommand(OffsetDateTime effectiveFrom, String changeNote, long version) {}

    private record RuleSetHeader(
            UUID id, String typeCode, String name, String description, UUID currentVersionId) {}

    private record VersionHeader(
            UUID id,
            UUID ruleSetId,
            String typeCode,
            int versionNo,
            String status,
            String hitPolicy,
            OffsetDateTime effectiveFrom,
            OffsetDateTime publishedAt,
            UUID publishedBy,
            String changeNote,
            long version) {}

    private record SourceVersion(UUID id, String hitPolicy) {}
}
