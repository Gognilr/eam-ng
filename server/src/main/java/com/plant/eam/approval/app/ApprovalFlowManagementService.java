package com.plant.eam.approval.app;

import com.plant.eam.approval.api.ApprovalFlowApi;
import com.plant.eam.approval.api.ApprovalFlowDefinition;
import com.plant.eam.approval.api.ApprovalFlowDraftView;
import com.plant.eam.approval.api.ApprovalFlowNodeDefinition;
import com.plant.eam.approval.api.ApprovalFlowNodeSimulation;
import com.plant.eam.approval.api.ApprovalFlowSimulation;
import com.plant.eam.approval.domain.ApprovalErrors;
import com.plant.eam.approval.infra.engine.ApprovalEnginePort;
import com.plant.eam.approval.infra.engine.EngineDefinitionRef;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.spi.ConfigApplyMode;
import com.plant.eam.config.spi.ConfigChangeType;
import com.plant.eam.config.spi.ConfigContributor;
import com.plant.eam.config.spi.ConfigDiffEntry;
import com.plant.eam.config.spi.ConfigDiffResult;
import com.plant.eam.config.spi.ConfigItem;
import com.plant.eam.config.spi.ExportScope;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Service
public class ApprovalFlowManagementService implements ApprovalFlowApi, ConfigContributor {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final ApprovalFlowValidator validator;
    private final ApprovalEnginePort enginePort;
    private final ApproverResolver approverResolver;
    private final ApprovalFlowNavigator navigator;
    private final CurrentUserApi currentUserApi;
    private final AuditApi auditApi;
    private final Ids ids;
    private final Clock clock;

    public ApprovalFlowManagementService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            ApprovalFlowValidator validator,
            ApprovalEnginePort enginePort,
            ApproverResolver approverResolver,
            ApprovalFlowNavigator navigator,
            CurrentUserApi currentUserApi,
            AuditApi auditApi,
            Ids ids,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.validator = validator;
        this.enginePort = enginePort;
        this.approverResolver = approverResolver;
        this.navigator = navigator;
        this.currentUserApi = currentUserApi;
        this.auditApi = auditApi;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public String section() {
        return "approval";
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApprovalFlowDraftView> list() {
        return jdbcTemplate
                .query(
                        "select flow_code from wf.apv_flow order by flow_code",
                        (rs, rowNum) -> rs.getString(1))
                .stream()
                .map(this::bestView)
                .flatMap(Optional::stream)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ApprovalFlowDraftView draft(String flowCode) {
        return bestView(flowCode)
                .orElseThrow(() -> new BizException(ApprovalErrors.FLOW_VERSION_NOT_FOUND));
    }

    @Override
    @Transactional
    public ApprovalFlowDraftView saveDraft(
            String flowCode, ApprovalFlowDefinition definition, long expectedVersion) {
        if (definition == null || !flowCode.equals(definition.flowCode())) {
            throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
        }
        validator.validate(definition);
        CurrentUser actor = currentUserApi.current();
        ApprovalFlowDraftView saved = saveDraftInternal(definition, expectedVersion, actor.id());
        audit(
                "approval.flow.draft.save",
                saved.flowId(),
                actor,
                "已保存审批流草稿",
                Map.of("flowCode", definition.flowCode(), "versionNo", saved.versionNo()));
        return saved;
    }

    @Override
    @Transactional
    public ApprovalFlowDraftView publish(
            String flowCode, UUID versionId, long expectedVersion, String changeNote) {
        if (changeNote == null
                || changeNote.isBlank()
                || changeNote.length()
                        > 500) { // hardcode-ok: 对应 P2 第 3.6 节 change_note varchar(500) 存储列
            throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
        }
        CurrentUser actor = currentUserApi.current();
        ApprovalFlowDraftView published =
                publishInternal(flowCode, versionId, expectedVersion, changeNote, actor.id());
        audit(
                "approval.flow.publish",
                published.flowId(),
                actor,
                "已发布审批流版本",
                Map.of("flowCode", flowCode, "versionNo", published.versionNo()));
        return published;
    }

    @Override
    @Transactional(readOnly = true)
    public ApprovalFlowSimulation simulate(
            String flowCode, String docType, UUID applicantUserId, Map<String, Object> facts) {
        VersionRow version =
                bestVersion(flowCode)
                        .orElseThrow(() -> new BizException(ApprovalErrors.FLOW_VERSION_NOT_FOUND));
        ApprovalFlowDefinition definition = readDefinition(version.definition());
        if (!definition.docType().equals(docType)) {
            throw new BizException(ApprovalErrors.FLOW_UNAVAILABLE);
        }
        validator.validate(definition);
        Map<String, Object> safeFacts =
                facts == null ? Map.of() : Collections.unmodifiableMap(new HashMap<>(facts));
        Map<String, ApprovalFlowNodeDefinition> nodes = new HashMap<>();
        definition.nodes().forEach(node -> nodes.put(node.nodeCode(), node));
        List<ApprovalFlowNodeSimulation> result = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        String current = definition.entryNodeCode();
        while (!"end".equals(current)) {
            if (!visited.add(current))
                throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
            ApprovalFlowNodeDefinition node = nodes.get(current);
            if (node == null) throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
            ApproverResolution resolution =
                    approverResolver.resolve(
                            docType,
                            objectMapper.valueToTree(node.approvers()),
                            objectMapper.valueToTree(node.fallback()),
                            node.excludeApplicant(),
                            safeFacts,
                            applicantUserId);
            String next = navigator.nextNode(definition, node.nodeCode(), safeFacts);
            result.add(
                    new ApprovalFlowNodeSimulation(
                            node.nodeCode(),
                            node.nodeName(),
                            resolution.users(),
                            resolution.nodeFallbackUsed(),
                            resolution.administratorFallbackUsed(),
                            next));
            current = next;
        }
        return new ApprovalFlowSimulation(flowCode, result);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConfigItem> export(ExportScope scope) {
        List<ConfigItem> result = new ArrayList<>();
        for (String flowCode :
                jdbcTemplate.query(
                        "select flow_code from wf.apv_flow order by flow_code",
                        (rs, rowNum) -> rs.getString(1))) {
            if (!scope.includes(flowCode)) continue;
            bestVersion(flowCode)
                    .ifPresent(
                            version -> {
                                ApprovalFlowDefinition definition =
                                        readDefinition(version.definition());
                                result.add(configItem(definition));
                            });
        }
        return List.copyOf(result);
    }

    @Override
    @Transactional(readOnly = true)
    public ConfigDiffResult diff(List<ConfigItem> incoming) {
        List<ConfigDiffEntry> entries =
                incoming.stream()
                        .map(
                                item -> {
                                    ConfigItem current = exportOne(item.code()).orElse(null);
                                    ConfigChangeType change =
                                            current == null
                                                    ? ConfigChangeType.NEW
                                                    : same(current, item)
                                                            ? ConfigChangeType.SAME
                                                            : ConfigChangeType.MODIFIED;
                                    return new ConfigDiffEntry(item.code(), item.name(), change);
                                })
                        .toList();
        return new ConfigDiffResult(section(), entries);
    }

    @Override
    @Transactional
    public void apply(List<ConfigItem> items, ConfigApplyMode mode) {
        if (mode != ConfigApplyMode.ADD_AND_UPDATE && mode != ConfigApplyMode.ADD_ONLY) {
            throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
        }
        for (ConfigItem item : items) {
            ApprovalFlowDefinition definition = decode(item);
            validator.validate(definition);
            if (!item.code().equals(definition.flowCode())) {
                throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
            }
            ConfigItem current = exportOne(item.code()).orElse(null);
            if (mode == ConfigApplyMode.ADD_ONLY && current != null)
                throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
            if (current != null && same(current, item)) continue;
            ApprovalFlowDraftView draft = draftIfPresent(item.code()).orElse(null);
            if (mode == ConfigApplyMode.ADD_ONLY && draft != null)
                throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
            saveDraftInternal(definition, draft == null ? -1 : draft.version(), currentActorId());
        }
    }

    /** Dev/test fixture path: default flows are stored as drafts, then published for scenarios. */
    @Transactional
    public void seedDefault(ApprovalFlowDefinition definition) {
        validator.validate(definition);
        Optional<VersionRow> current = bestVersion(definition.flowCode());
        if (current.isPresent()
                && "PUBLISHED".equals(current.get().status())
                && current.get().definition().equals(writeJson(definition))) return;
        ApprovalFlowDraftView draft =
                saveDraftInternal(
                        definition,
                        draftIfPresent(definition.flowCode())
                                .map(ApprovalFlowDraftView::version)
                                .orElse(-1L),
                        null);
        publishInternal(
                definition.flowCode(), draft.versionId(), draft.version(), "dev/test 默认示例流程", null);
    }

    private ApprovalFlowDraftView saveDraftInternal(
            ApprovalFlowDefinition definition, long expectedVersion, UUID actorId) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID flowId = lockOrCreateFlow(definition, actorId);
        Optional<VersionRow> existing = draftVersion(flowId, true);
        if (existing.isPresent()) {
            VersionRow draft = existing.get();
            if (draft.version() != expectedVersion) {
                throw new BizException(ApprovalErrors.FLOW_VERSION_CONFLICT);
            }
            jdbcTemplate.update(
                    "update wf.apv_flow_version set definition = ?::jsonb, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and status = 'DRAFT'",
                    writeJson(definition),
                    now,
                    actorId,
                    draft.id(),
                    expectedVersion);
            jdbcTemplate.update(
                    "update wf.apv_flow set name = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ?",
                    definition.name(),
                    now,
                    actorId,
                    flowId);
            return draftById(draft.id());
        }
        if (expectedVersion != -1 && expectedVersion != 0) {
            throw new BizException(ApprovalErrors.FLOW_VERSION_CONFLICT);
        }
        Integer nextVersion =
                jdbcTemplate.queryForObject(
                        "select coalesce(max(version_no), 0) + 1 from wf.apv_flow_version where flow_id = ?",
                        Integer.class,
                        flowId);
        UUID versionId = ids.newId();
        jdbcTemplate.update(
                "insert into wf.apv_flow_version (id, created_at, created_by, updated_at, updated_by, version, flow_id, version_no, status, definition) values (?, ?, ?, ?, ?, 0, ?, ?, 'DRAFT', ?::jsonb)",
                versionId,
                now,
                actorId,
                now,
                actorId,
                flowId,
                nextVersion,
                writeJson(definition));
        jdbcTemplate.update(
                "update wf.apv_flow set name = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ?",
                definition.name(),
                now,
                actorId,
                flowId);
        return draftById(versionId);
    }

    private ApprovalFlowDraftView publishInternal(
            String flowCode,
            UUID versionId,
            long expectedVersion,
            String changeNote,
            UUID actorId) {
        UUID flowId =
                jdbcTemplate
                        .query(
                                "select id from wf.apv_flow where flow_code = ? for update",
                                (rs, rowNum) -> rs.getObject(1, UUID.class),
                                flowCode)
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(ApprovalErrors.FLOW_VERSION_NOT_FOUND));
        VersionRow candidate =
                jdbcTemplate
                        .query(
                                "select v.id, v.flow_id, v.version_no, v.version, v.status, v.definition::text from wf.apv_flow_version v where v.flow_id = ? and v.id = ? for update",
                                (rs, rowNum) ->
                                        new VersionRow(
                                                rs.getObject("id", UUID.class),
                                                rs.getObject("flow_id", UUID.class),
                                                rs.getInt("version_no"),
                                                rs.getLong("version"),
                                                rs.getString("status"),
                                                rs.getString("definition")),
                                flowId,
                                versionId)
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(ApprovalErrors.FLOW_VERSION_NOT_FOUND));
        if (!"DRAFT".equals(candidate.status()) || candidate.version() != expectedVersion) {
            throw new BizException(ApprovalErrors.FLOW_VERSION_CONFLICT);
        }
        ApprovalFlowDefinition definition = readDefinition(candidate.definition());
        validator.validate(definition);
        EngineDefinitionRef deployed = enginePort.deploy(definition, candidate.versionNo());
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID currentVersionId =
                jdbcTemplate.queryForObject(
                        "select current_version_id from wf.apv_flow where id = ? for update",
                        UUID.class,
                        candidate.flowId());
        if (currentVersionId != null) {
            jdbcTemplate.update(
                    "update wf.apv_flow_version set status = 'RETIRED', updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'PUBLISHED'",
                    now,
                    actorId,
                    currentVersionId);
        }
        int changed =
                jdbcTemplate.update(
                        "update wf.apv_flow_version set status = 'PUBLISHED', engine_def_id = ?, engine_def_version = ?, published_at = ?, published_by = ?, change_note = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and status = 'DRAFT'",
                        deployed.id(),
                        deployed.version(),
                        now,
                        actorId,
                        changeNote,
                        now,
                        actorId,
                        versionId,
                        expectedVersion);
        if (changed != 1) throw new BizException(ApprovalErrors.FLOW_VERSION_CONFLICT);
        jdbcTemplate.update(
                "update wf.apv_flow set current_version_id = ?, engine_def_id = ?, engine_def_version = ?, enabled = true, name = ?, doc_type = ?, gate_code = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ?",
                versionId,
                deployed.id(),
                deployed.version(),
                definition.name(),
                definition.docType(),
                definition.gateCode(),
                now,
                actorId,
                candidate.flowId());
        return draftById(versionId);
    }

    private UUID lockOrCreateFlow(ApprovalFlowDefinition definition, UUID actorId) {
        Optional<FlowRow> existing =
                jdbcTemplate
                        .query(
                                "select id, doc_type, gate_code from wf.apv_flow where flow_code = ? for update",
                                (rs, rowNum) ->
                                        new FlowRow(
                                                rs.getObject("id", UUID.class),
                                                rs.getString("doc_type"),
                                                rs.getString("gate_code")),
                                definition.flowCode())
                        .stream()
                        .findFirst();
        if (existing.isPresent()) {
            FlowRow flow = existing.get();
            if (!flow.docType().equals(definition.docType())
                    || !flow.gateCode().equals(definition.gateCode())) {
                throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
            }
            return flow.id();
        }
        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into wf.apv_flow (id, created_at, created_by, updated_at, updated_by, version, flow_code, name, doc_type, gate_code, enabled) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, false)",
                id,
                now,
                actorId,
                now,
                actorId,
                definition.flowCode(),
                definition.name(),
                definition.docType(),
                definition.gateCode());
        return id;
    }

    private Optional<ApprovalFlowDraftView> draftIfPresent(String flowCode) {
        return jdbcTemplate
                .query(
                        "select v.id from wf.apv_flow f join wf.apv_flow_version v on v.flow_id = f.id where f.flow_code = ? and v.status = 'DRAFT' order by v.version_no desc limit 1",
                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                        flowCode)
                .stream()
                .findFirst()
                .map(this::draftById);
    }

    private Optional<VersionRow> draftVersion(UUID flowId, boolean lock) {
        String query =
                lock
                        ? "select id, flow_id, version_no, version, status, definition::text from wf.apv_flow_version where flow_id = ? and status = 'DRAFT' order by version_no desc limit 1 for update"
                        : "select id, flow_id, version_no, version, status, definition::text from wf.apv_flow_version where flow_id = ? and status = 'DRAFT' order by version_no desc limit 1";
        return jdbcTemplate.query(query, (rs, rowNum) -> versionRow(rs), flowId).stream()
                .findFirst();
    }

    private Optional<VersionRow> bestVersion(String flowCode) {
        Optional<UUID> flowId =
                jdbcTemplate
                        .query(
                                "select id from wf.apv_flow where flow_code = ?",
                                (rs, rowNum) -> rs.getObject(1, UUID.class),
                                flowCode)
                        .stream()
                        .findFirst();
        if (flowId.isEmpty()) return Optional.empty();
        Optional<VersionRow> draft = draftVersion(flowId.get(), false);
        if (draft.isPresent()) return draft;
        return jdbcTemplate
                .query(
                        "select id, flow_id, version_no, version, status, definition::text from wf.apv_flow_version where id = (select current_version_id from wf.apv_flow where id = ?)",
                        (rs, rowNum) -> versionRow(rs),
                        flowId.get())
                .stream()
                .findFirst();
    }

    private Optional<ApprovalFlowDraftView> bestView(String flowCode) {
        return bestVersion(flowCode).map(version -> toView(version));
    }

    private ApprovalFlowDraftView draftById(UUID versionId) {
        VersionRow version =
                jdbcTemplate
                        .query(
                                "select id, flow_id, version_no, version, status, definition::text from wf.apv_flow_version where id = ?",
                                (rs, rowNum) -> versionRow(rs),
                                versionId)
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(ApprovalErrors.FLOW_VERSION_NOT_FOUND));
        return toView(version);
    }

    private ApprovalFlowDraftView toView(VersionRow version) {
        return new ApprovalFlowDraftView(
                version.flowId(),
                version.id(),
                version.versionNo(),
                version.version(),
                version.status(),
                readDefinition(version.definition()));
    }

    private VersionRow versionRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new VersionRow(
                rs.getObject("id", UUID.class),
                rs.getObject("flow_id", UUID.class),
                rs.getInt("version_no"),
                rs.getLong("version"),
                rs.getString("status"),
                rs.getString("definition"));
    }

    private ConfigItem configItem(ApprovalFlowDefinition definition) {
        @SuppressWarnings("unchecked")
        Map<String, Object> content =
                (Map<String, Object>) objectMapper.convertValue(definition, Map.class);
        return new ConfigItem(definition.flowCode(), definition.name(), content, null);
    }

    private Optional<ConfigItem> exportOne(String flowCode) {
        return bestVersion(flowCode)
                .map(version -> configItem(readDefinition(version.definition())));
    }

    private boolean same(ConfigItem left, ConfigItem right) {
        return java.util.Objects.equals(left.name(), right.name())
                && objectMapper
                        .valueToTree(left.content())
                        .equals(objectMapper.valueToTree(right.content()));
    }

    private ApprovalFlowDefinition decode(ConfigItem item) {
        try {
            return objectMapper.convertValue(item.content(), ApprovalFlowDefinition.class);
        } catch (IllegalArgumentException exception) {
            throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
        }
    }

    private ApprovalFlowDefinition readDefinition(String json) {
        try {
            return objectMapper.readValue(json, ApprovalFlowDefinition.class);
        } catch (JacksonException exception) {
            throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
        }
    }

    private String writeJson(ApprovalFlowDefinition definition) {
        try {
            return objectMapper.writeValueAsString(definition);
        } catch (JacksonException exception) {
            throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
        }
    }

    private UUID currentActorId() {
        return currentUserApi.current().id();
    }

    private void audit(String action, UUID id, CurrentUser actor, String summary, Object detail) {
        auditApi.log(
                new AuditCommand(
                        "CONFIG",
                        action,
                        "approval",
                        "APPROVAL_FLOW",
                        id,
                        actor.id(),
                        actor.username(),
                        summary,
                        detail));
    }

    private record FlowRow(UUID id, String docType, String gateCode) {}

    private record VersionRow(
            UUID id, UUID flowId, int versionNo, long version, String status, String definition) {}
}
