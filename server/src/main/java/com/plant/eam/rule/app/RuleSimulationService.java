package com.plant.eam.rule.app;

import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.Ids;
import com.plant.eam.common.PageQuery;
import com.plant.eam.common.PageResult;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.rule.api.Decision;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.rule.api.HistoricalFact;
import com.plant.eam.rule.api.HistoricalFactProvider;
import com.plant.eam.rule.api.HistoryCursor;
import com.plant.eam.rule.api.HistoryPage;
import com.plant.eam.rule.api.RuleSimulationDifference;
import com.plant.eam.rule.api.RuleSimulationJobView;
import com.plant.eam.rule.domain.RuleErrors;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** 持久化并执行按数据范围加载的批量规则试算。 */
@Service
public class RuleSimulationService {

    private static final String LOOKBACK_PARAMETER = "rule.batch-simulation-lookback-months";
    private static final int HISTORY_PAGE_SIZE = 500;
    private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {};
    private static final String SAFE_FAILURE_SUMMARY = "规则版本或历史单据无法完成比较";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Ids ids;
    private final Clock clock;
    private final ParamApi paramApi;
    private final CurrentUserApi currentUserApi;
    private final DataScopeChecker dataScopeChecker;
    private final RuleEngineService ruleEngineService;
    private final RuleSetTypeCatalog typeCatalog;
    private final Map<String, HistoricalFactProvider> providers;

    public RuleSimulationService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            Ids ids,
            Clock clock,
            ParamApi paramApi,
            CurrentUserApi currentUserApi,
            DataScopeChecker dataScopeChecker,
            RuleEngineService ruleEngineService,
            RuleSetTypeCatalog typeCatalog,
            List<HistoricalFactProvider> providers) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.ids = ids;
        this.clock = clock;
        this.paramApi = paramApi;
        this.currentUserApi = currentUserApi;
        this.dataScopeChecker = dataScopeChecker;
        this.ruleEngineService = ruleEngineService;
        this.typeCatalog = typeCatalog;
        java.util.Map<String, HistoricalFactProvider> registered = new java.util.HashMap<>();
        for (HistoricalFactProvider provider : providers) {
            if (registered.putIfAbsent(provider.docType(), provider) != null) {
                throw new IllegalStateException("历史事实提供方单据类型重复");
            }
        }
        this.providers = Map.copyOf(registered);
    }

    @Transactional
    public RuleSimulationJobView create(UUID draftVersionId) {
        VersionRef draft =
                jdbcTemplate
                        .query(
                                "select s.id as rule_set_id, s.type_code, s.current_version_id, v.status from sys.rule_set_version v join sys.rule_set s on s.id = v.rule_set_id where v.id = ? for update of v, s",
                                (rs, rowNum) ->
                                        new VersionRef(
                                                rs.getObject("rule_set_id", UUID.class),
                                                rs.getString("type_code"),
                                                rs.getObject("current_version_id", UUID.class),
                                                rs.getString("status")),
                                draftVersionId)
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(RuleErrors.RULE_SET_NOT_FOUND));
        if (!"DRAFT".equals(draft.status()) || draft.currentVersionId() == null) {
            throw new BizException(RuleErrors.DRAFT_IMMUTABLE);
        }
        var type = typeCatalog.require(draft.typeCode());
        if (type.docType() == null || !providers.containsKey(type.docType())) {
            throw new BizException(RuleErrors.SIMULATION_FAILED);
        }
        int lookbackMonths = paramApi.requiredInteger(LOOKBACK_PARAMETER);
        if (lookbackMonths <= 0) throw new BizException(RuleErrors.SIMULATION_FAILED);
        UUID jobId = ids.newId();
        UUID actorId = currentUserApi.current().id();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.rule_simulation_job (id, created_at, created_by, updated_at, updated_by, version, rule_type_code, draft_version_id, current_version_id, lookback_months, status) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, 'PENDING')",
                jobId,
                now,
                actorId,
                now,
                actorId,
                draft.typeCode(),
                draftVersionId,
                draft.currentVersionId(),
                lookbackMonths);
        return view(requiredJob(jobId, actorId));
    }

    @Transactional(readOnly = true)
    public RuleSimulationJobView get(UUID jobId) {
        return view(requiredJob(jobId, currentUserApi.current().id()));
    }

    @Transactional(readOnly = true)
    public PageResult<RuleSimulationDifference> differences(UUID jobId, PageQuery page) {
        UUID actorId = currentUserApi.current().id();
        requiredJob(jobId, actorId);
        List<RuleSimulationDifference> visible = new ArrayList<>();
        List<DiffRef> refs =
                jdbcTemplate.query(
                        "select id, doc_type, doc_id from sys.rule_simulation_result where job_id = ? order by doc_type, doc_id",
                        (rs, rowNum) ->
                                new DiffRef(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class)),
                        jobId);
        for (DiffRef ref : refs) {
            try {
                dataScopeChecker.requireRead(ref.docType(), ref.docId());
            } catch (BizException exception) {
                if (exception.status() == org.springframework.http.HttpStatus.NOT_FOUND) continue;
                throw exception;
            }
            visible.add(loadDifference(ref.id(), ref.docType(), ref.docId()));
        }
        long offset = ((long) page.page() - 1) * page.size();
        int start = (int) Math.min(offset, visible.size());
        int end = Math.min(start + page.size(), visible.size());
        return new PageResult<>(
                visible.subList(start, end), visible.size(), page.page(), page.size());
    }

    @Transactional
    public boolean processPending() {
        List<UUID> pending =
                jdbcTemplate.query(
                        "select id from sys.rule_simulation_job where status = 'PENDING' order by created_at, id limit 1 for update skip locked",
                        (rs, rowNum) -> rs.getObject("id", UUID.class));
        if (pending.isEmpty()) return false;
        UUID jobId = pending.getFirst();
        OffsetDateTime startedAt = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "update sys.rule_simulation_job set status = 'RUNNING', started_at = ?, updated_at = ?, version = version + 1 where id = ? and status = 'PENDING'",
                startedAt,
                startedAt,
                jobId);
        SimulationJob job = loadJob(jobId);
        try {
            process(job);
            OffsetDateTime completedAt = OffsetDateTime.now(clock);
            jdbcTemplate.update(
                    "update sys.rule_simulation_job set status = 'COMPLETED', completed_at = ?, updated_at = ?, version = version + 1 where id = ? and status = 'RUNNING'",
                    completedAt,
                    completedAt,
                    jobId);
        } catch (RuntimeException exception) {
            OffsetDateTime completedAt = OffsetDateTime.now(clock);
            jdbcTemplate.update(
                    "update sys.rule_simulation_job set status = 'FAILED', error_summary = ?, completed_at = ?, updated_at = ?, version = version + 1 where id = ? and status = 'RUNNING'",
                    SAFE_FAILURE_SUMMARY,
                    completedAt,
                    completedAt,
                    jobId);
        }
        return true;
    }

    private void process(SimulationJob job) {
        var type = typeCatalog.require(job.ruleTypeCode());
        HistoricalFactProvider provider = providers.get(type.docType());
        if (provider == null) throw new BizException(RuleErrors.SIMULATION_FAILED);
        OffsetDateTime since = OffsetDateTime.now(clock).minusMonths(job.lookbackMonths());
        HistoryCursor cursor = null;
        long scanned = 0;
        long differences = 0;
        while (true) {
            HistoryPage history =
                    provider.loadRecent(job.createdBy(), since, cursor, HISTORY_PAGE_SIZE);
            if (history.items().size() > HISTORY_PAGE_SIZE) {
                throw new BizException(RuleErrors.SIMULATION_FAILED);
            }
            for (HistoricalFact historical : history.items()) {
                DecisionOutcome current =
                        evaluate(
                                job.ruleTypeCode(),
                                job.currentVersionId(),
                                historical.facts(),
                                false);
                DecisionOutcome draft =
                        evaluate(
                                job.ruleTypeCode(), job.draftVersionId(), historical.facts(), true);
                scanned++;
                if (!same(current, draft)) {
                    insertDifference(job, type.docType(), historical.docId(), current, draft);
                    differences++;
                }
            }
            jdbcTemplate.update(
                    "update sys.rule_simulation_job set scanned_count = ?, difference_count = ?, updated_at = ?, version = version + 1 where id = ? and status = 'RUNNING'",
                    scanned,
                    differences,
                    OffsetDateTime.now(clock),
                    job.id());
            HistoryCursor next = history.nextCursor();
            if (next == null) break;
            if (history.items().isEmpty() || next.equals(cursor)) {
                throw new BizException(RuleErrors.SIMULATION_FAILED);
            }
            cursor = next;
        }
    }

    private DecisionOutcome evaluate(String typeCode, UUID versionId, Facts facts, boolean draft) {
        try {
            Decision decision =
                    draft
                            ? ruleEngineService.evaluateDraft(typeCode, versionId, facts)
                            : ruleEngineService.evaluate(typeCode, versionId, facts);
            return new DecisionOutcome(decision.matchedRowIds(), decision.outputs(), true);
        } catch (BizException exception) {
            if (!RuleErrors.NO_RULE_MATCHED.code().equals(exception.code())) throw exception;
            return new DecisionOutcome(List.of(), Map.of(), false);
        }
    }

    private boolean same(DecisionOutcome first, DecisionOutcome second) {
        return first.matched() == second.matched()
                && first.matchedRowIds().equals(second.matchedRowIds())
                && objectMapper
                        .valueToTree(first.outputs())
                        .equals(objectMapper.valueToTree(second.outputs()));
    }

    private void insertDifference(
            SimulationJob job,
            String docType,
            UUID docId,
            DecisionOutcome current,
            DecisionOutcome draft) {
        jdbcTemplate.update(
                connection -> {
                    var statement =
                            connection.prepareStatement(
                                    "insert into sys.rule_simulation_result (id, created_at, job_id, doc_type, doc_id, current_matched_row_ids, draft_matched_row_ids, current_outputs, draft_outputs) values (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb)");
                    statement.setObject(1, ids.newId());
                    statement.setObject(2, OffsetDateTime.now(clock));
                    statement.setObject(3, job.id());
                    statement.setString(4, docType);
                    statement.setObject(5, docId);
                    statement.setArray(
                            6,
                            connection.createArrayOf(
                                    "uuid", current.matchedRowIds().toArray(UUID[]::new)));
                    statement.setArray(
                            7,
                            connection.createArrayOf(
                                    "uuid", draft.matchedRowIds().toArray(UUID[]::new)));
                    statement.setString(8, writeJson(current.outputs()));
                    statement.setString(9, writeJson(draft.outputs()));
                    return statement;
                });
    }

    private RuleSimulationDifference loadDifference(UUID id, String docType, UUID docId) {
        return jdbcTemplate.queryForObject(
                "select current_matched_row_ids, draft_matched_row_ids, current_outputs::text as current_outputs, draft_outputs::text as draft_outputs from sys.rule_simulation_result where id = ?",
                (rs, rowNum) ->
                        new RuleSimulationDifference(
                                docType,
                                docId,
                                readUuidArray(rs.getArray("current_matched_row_ids")),
                                readUuidArray(rs.getArray("draft_matched_row_ids")),
                                readMap(rs.getString("current_outputs")),
                                readMap(rs.getString("draft_outputs"))),
                id);
    }

    private List<UUID> readUuidArray(java.sql.Array array) throws java.sql.SQLException {
        Object[] values = (Object[]) array.getArray();
        List<UUID> result = new ArrayList<>(values.length);
        for (Object value : values)
            result.add(value instanceof UUID uuid ? uuid : UUID.fromString(value.toString()));
        return List.copyOf(result);
    }

    private SimulationJob requiredJob(UUID jobId, UUID actorId) {
        SimulationJob job = loadJob(jobId);
        if (!actorId.equals(job.createdBy()))
            throw new BizException(RuleErrors.SIMULATION_NOT_FOUND);
        return job;
    }

    private SimulationJob loadJob(UUID jobId) {
        return jdbcTemplate
                .query(
                        "select id, created_by, rule_type_code, draft_version_id, current_version_id, lookback_months, status, scanned_count, difference_count, error_summary, started_at, completed_at from sys.rule_simulation_job where id = ?",
                        (rs, rowNum) ->
                                new SimulationJob(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("created_by", UUID.class),
                                        rs.getString("rule_type_code"),
                                        rs.getObject("draft_version_id", UUID.class),
                                        rs.getObject("current_version_id", UUID.class),
                                        rs.getInt("lookback_months"),
                                        rs.getString("status"),
                                        rs.getLong("scanned_count"),
                                        rs.getLong("difference_count"),
                                        rs.getString("error_summary"),
                                        rs.getObject("started_at", OffsetDateTime.class),
                                        rs.getObject("completed_at", OffsetDateTime.class)),
                        jobId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(RuleErrors.SIMULATION_NOT_FOUND));
    }

    private RuleSimulationJobView view(SimulationJob job) {
        return new RuleSimulationJobView(
                job.id(),
                job.ruleTypeCode(),
                job.draftVersionId(),
                job.currentVersionId(),
                job.lookbackMonths(),
                job.status(),
                job.scannedCount(),
                job.differenceCount(),
                job.errorSummary(),
                job.startedAt(),
                job.completedAt());
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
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

    private record VersionRef(
            UUID ruleSetId, String typeCode, UUID currentVersionId, String status) {}

    private record SimulationJob(
            UUID id,
            UUID createdBy,
            String ruleTypeCode,
            UUID draftVersionId,
            UUID currentVersionId,
            int lookbackMonths,
            String status,
            long scannedCount,
            long differenceCount,
            String errorSummary,
            OffsetDateTime startedAt,
            OffsetDateTime completedAt) {}

    private record DiffRef(UUID id, String docType, UUID docId) {}

    private record DecisionOutcome(
            List<UUID> matchedRowIds, Map<String, Object> outputs, boolean matched) {}
}
