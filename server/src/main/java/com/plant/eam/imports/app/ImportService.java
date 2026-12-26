package com.plant.eam.imports.app;

import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.DictionaryApi;
import com.plant.eam.file.api.*;
import com.plant.eam.imports.api.*;
import com.plant.eam.imports.domain.ImportErrors;
import com.plant.eam.imports.infra.ImportOutputFile;
import java.io.*;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class ImportService {
    private static final int ERROR_MESSAGE_LIMIT = 300; // hardcode-ok: imp_error.message 列长
    private static final int BATCH_SIZE = 500; // hardcode-ok: P3 4.2 固定分批事务骨架
    private static final int PREVIEW_SIZE = 100; // hardcode-ok: P3 4.2 固定预览行数
    private final Map<String, ImportDef> definitions;
    private final JdbcTemplate jdbc;
    private final FileApi files;
    private final PermissionApi permissions;
    private final DictionaryApi dictionaries;
    private final AuditApi audit;
    private final ImportWorkbook workbook;
    private final ImportIssueSource issueSource;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final TransactionTemplate transactions;

    public ImportService(
            List<ImportDef> definitions,
            JdbcTemplate jdbc,
            FileApi files,
            PermissionApi permissions,
            DictionaryApi dictionaries,
            AuditApi audit,
            ImportWorkbook workbook,
            ImportIssueSource issueSource,
            Ids ids,
            Clock clock,
            ObjectMapper mapper,
            PlatformTransactionManager manager) {
        this.definitions =
                definitions.stream().collect(Collectors.toUnmodifiableMap(ImportDef::code, d -> d));
        this.jdbc = jdbc;
        this.files = files;
        this.permissions = permissions;
        this.dictionaries = dictionaries;
        this.audit = audit;
        this.workbook = workbook;
        this.issueSource = issueSource;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
        this.transactions = new TransactionTemplate(manager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public List<ImportDefinitionView> definitions() {
        UUID actor = actor();
        return definitions.values().stream()
                .filter(d -> allowed(d, actor))
                .sorted(Comparator.comparing(ImportDef::code))
                .map(
                        d ->
                                new ImportDefinitionView(
                                        d.code(),
                                        d.name(),
                                        d.params(),
                                        d.dependsOn(),
                                        d.attachmentCategories()))
                .toList();
    }

    public record ImportDefinitionView(
            String code,
            String name,
            List<ImportParam> params,
            List<String> dependsOn,
            List<String> attachmentCategories) {}

    public byte[] template(String code, Map<String, Object> params) {
        var def = definition(code);
        require(def, actor());
        validateParams(def, params);
        Map<String, List<String>> values = new HashMap<>();
        for (var type : dictionaries.all())
            values.put(
                    type.code(),
                    type.items().stream().filter(i -> i.enabled()).map(i -> i.code()).toList());
        return workbook.template(def.columns(params), values);
    }

    @Transactional
    public ImportJobView create(
            String code,
            Map<String, Object> params,
            UUID sourceFileId,
            List<ImportAttachment> attachments) {
        UUID actor = actor();
        var def = definition(code);
        require(def, actor);
        validateParams(def, params);
        var payload = files.uploaded(sourceFileId);
        List<ImportColumn> columns = def.columns(params);
        var rows = workbook.read(payload.content(), columns);
        var fileIds = new HashMap<ImportRowKey, List<UUID>>();
        var errors = new LinkedHashMap<ImportRowKey, List<ImportFieldError>>();
        Map<String, List<UUID>> byName = new HashMap<>();
        for (var attachment : attachments) {
            if (sourceFileId.equals(attachment.fileId()))
                throw new BizException(ImportErrors.ATTACHMENT_INVALID);
            var file = files.uploaded(attachment.fileId());
            byName.computeIfAbsent(file.fileName(), k -> new ArrayList<>())
                    .add(attachment.fileId());
        }
        Map<String, Long> nameUses =
                rows.stream()
                        .flatMap(
                                r ->
                                        columns.stream()
                                                .filter(c -> c.type() == ImportValueType.FILE)
                                                .map(c -> r.values().get(c.code())))
                        .filter(Objects::nonNull)
                        .map(Object::toString)
                        .filter(n -> !n.isBlank())
                        .collect(Collectors.groupingBy(n -> n, Collectors.counting()));
        for (var row : rows) {
            List<UUID> rowFiles = new ArrayList<>();
            List<ImportFieldError> rowErrors = new ArrayList<>();
            for (var column : columns) {
                var value = row.values().get(column.code());
                if (column.required() && (value == null || value.toString().isBlank()))
                    rowErrors.add(new ImportFieldError(column.code(), "必填列不能为空"));
                if (column.type() == ImportValueType.FILE
                        && value != null
                        && !value.toString().isBlank()) {
                    String name = value.toString();
                    var matches = byName.getOrDefault(name, List.of());
                    if (matches.size() != 1 || nameUses.getOrDefault(name, 0L) != 1)
                        rowErrors.add(new ImportFieldError(column.code(), "附件缺失或文件名不唯一"));
                    else rowFiles.add(matches.getFirst());
                }
            }
            fileIds.put(ImportRowKey.of(row), List.copyOf(rowFiles));
            if (!rowErrors.isEmpty()) errors.put(ImportRowKey.of(row), rowErrors);
        }
        UUID id = ids.newId();
        String hash = ImportFingerprint.source(payload.content());
        var context = context(def, rows, params, actor, id, hash, fileIds, false);
        var seen = new HashMap<String, ImportRowKey>();
        var duplicates = new HashSet<ImportRowKey>();
        for (var row : rows) {
            var key = ImportRowKey.of(row);
            for (String identifier : def.duplicateKeys(row, context)) {
                var first = seen.putIfAbsent(identifier, key);
                if (first != null && !first.equals(key)) {
                    duplicates.add(first);
                    duplicates.add(key);
                }
            }
        }
        var intents = new LinkedHashMap<String, Intent>();
        for (var row : rows) {
            var key = ImportRowKey.of(row);
            var rowErrors = new ArrayList<>(errors.getOrDefault(key, List.of()));
            if (duplicates.contains(key))
                rowErrors.add(new ImportFieldError(null, "工作簿内存在重复业务标识，请核对后仅保留一行"));
            var checked = def.validate(row, context);
            rowErrors.addAll(checked.errors());
            if (rowErrors.isEmpty() && checked.action() != null)
                intents.put(key(row), intent(checked));
            if (!rowErrors.isEmpty()) {
                errors.put(key, List.copyOf(rowErrors));
                // 空值列在预览 JSON 中会省略，来源摘要必须从原行取，不能从展示内容重算。
                if (def instanceof ImportIssueReview reviewer)
                    intents.put(
                            key(row), new Intent(null, null, reviewer.issueSource(row, params)));
            }
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        Map<String, List<UUID>> storedFiles = new LinkedHashMap<>();
        fileIds.forEach(
                (key, value) -> storedFiles.put(key.sheetIndex() + ":" + key.rowNumber(), value));
        jdbc.update(
                "insert into sys.imp_job(id,created_at,created_by,updated_at,updated_by,def_code,params,source_file_id,status,total_rows,error_rows,preview,row_file_ids,source_sha256,row_intents) values (?,?,?,?,?,?,?::jsonb,?,'VALIDATED',?,?,?::jsonb,?::jsonb,?,?::jsonb)",
                id,
                now,
                actor,
                now,
                actor,
                code,
                mapper.writeValueAsString(params),
                sourceFileId,
                rows.size(),
                errors.size(),
                mapper.writeValueAsString(rows.stream().limit(PREVIEW_SIZE).toList()),
                mapper.writeValueAsString(storedFiles),
                hash,
                mapper.writeValueAsString(intents));
        files.attachPrivate(sourceFileId, "IMPORT_JOB", id, "IMPORT");
        if (!errors.isEmpty()) {
            for (var row : rows)
                saveErrors(id, row, errors.getOrDefault(ImportRowKey.of(row), List.of()));
            UUID errorFile =
                    store(id, workbook.errors(payload.content(), errors), "import-errors.xlsx");
            jdbc.update("update sys.imp_job set error_file_id=? where id=?", errorFile, id);
        }
        audit.log(
                new AuditCommand(
                        "CONFIG",
                        "imports.validate",
                        "imports",
                        null,
                        id,
                        actor,
                        null,
                        "导入预校验完成",
                        Map.of("totalRows", rows.size(), "errorRows", errors.size())));
        return job(id);
    }

    private record Intent(String action, String binding, ImportRow issueSource) {}

    private static String key(ImportRow row) {
        return row.sheetIndex() + ":" + row.rowNumber();
    }

    private static Intent intent(RowResult checked) {
        return checked.action() == null
                ? null
                : new Intent(checked.action(), checked.binding(), null);
    }

    private ImportContext context(
            ImportDef def,
            List<ImportRow> rows,
            Map<String, Object> params,
            UUID actor,
            UUID jobId,
            String hash,
            Map<ImportRowKey, List<UUID>> filesByRow,
            boolean confirming) {
        var references = new HashMap<String, Object>();
        references.put("jobId", jobId);
        references.put("confirming", confirming);
        references.put("sourceHash", hash);
        var base = new ImportContext(params, actor, references, filesByRow);
        var resolved = def.prepareReferences(rows, base);
        if (resolved.isEmpty()) return base;
        resolved.forEach(
                (k, v) -> {
                    if (references.putIfAbsent(k, v) != null)
                        throw new IllegalStateException("导入引用标识冲突");
                });
        return new ImportContext(params, actor, references, filesByRow);
    }

    private void saveErrors(UUID id, ImportRow row, List<ImportFieldError> errors) {
        for (var error : errors)
            jdbc.update(
                    "insert into sys.imp_error(id,job_id,sheet_name,row_no,column_key,message) values (?,?,?,?,?,?)",
                    ids.newId(),
                    id,
                    row.sheetName(),
                    row.rowNumber(),
                    error.columnKey(),
                    limited(error.message()));
    }

    private static final class RowConflict extends RuntimeException {
        final ImportRow row;
        final List<ImportFieldError> errors;

        RowConflict(ImportRow row, List<ImportFieldError> errors) {
            super("确认导入时行校验冲突");
            this.row = row;
            this.errors = errors;
        }

        RowConflict(ImportRow row, String message) {
            this(row, List.of(new ImportFieldError(null, message)));
        }
    }

    private UpsertResult execute(
            ImportDef def, ImportRow row, ImportContext context, Intent expected) {
        try {
            var prepared = def.prepareWrite(row, context);
            RowResult checked = prepared.checked();
            if (!checked.valid()) throw new RowConflict(row, checked.errors());
            if (!Objects.equals(expected, intent(checked)))
                throw new RowConflict(row, "预览后目标、安装关系、模板或版本已变化，请重新核对并预校验");
            var result = Objects.requireNonNull(prepared.write().get());
            if (expected != null && !expected.action().equals(result.action()))
                throw new RowConflict(row, "实际写入动作与预览不一致，请重新核对并预校验");
            return result;
        } catch (RowConflict e) {
            throw e;
        } catch (RuntimeException e) {
            // 不把原始异常、SQL、行内容或范围外对象信息写入回执。
            throw new RowConflict(row, "当前行未能确认，请核对目标、版本、引用和权限后重新预校验");
        }
    }

    @Transactional
    public List<UUID> submitMasterReview(UUID id, int version) {
        var user = actor();
        var job = owned(id, user);
        var def = definition(job.code());
        require(def, user);
        if (!def.supportsMasterReview()
                || !"VALIDATED".equals(job.status())
                || job.errors() != 0
                || job.version() != version) throw new BizException(ImportErrors.STATE_CONFLICT);
        return masterReview(def, id, job, user, true);
    }

    private List<UUID> masterReview(ImportDef def, UUID id, Job job, UUID user, boolean submit) {
        var source = files.content(job.source(), false).content();
        var hash = ImportFingerprint.source(source);
        if (!hash.equals(job.sourceHash())) throw new BizException(ImportErrors.STATE_CONFLICT);
        var rows = workbook.read(source, def.columns(job.params()));
        var ctx = context(def, rows, job.params(), user, id, hash, job.rowFiles(), true);
        var current = new ArrayList<ImportRow>();
        for (var row : rows) {
            var checked = def.validate(row, ctx);
            if (checked.valid() && Objects.equals(intent(checked), job.intents().get(key(row))))
                current.add(row);
            else if (submit) throw new BizException(ImportErrors.STATE_CONFLICT);
            // 已漂移行仍由原确认路径按原意图比较并生成逐行错误，不能用于匹配审批。
        }
        return def.masterReview(current, ctx, submit);
    }

    public ImportJobView confirm(UUID id, int version) {
        UUID actor = actor();
        Job job =
                transactions.execute(
                        tx -> {
                            var current = owned(id, actor);
                            var def = definition(current.code());
                            require(def, actor);
                            if (!current.status().equals("VALIDATED") || current.errors() != 0)
                                throw new BizException(ImportErrors.STATE_CONFLICT);
                            if (current.version() != version)
                                throw new BizException(CommonErrors.VERSION_CONFLICT);
                            if (def.supportsMasterReview()
                                    && (current.count("CREATED") > 0
                                            || current.count("UPDATED") > 0))
                                masterReview(def, id, current, actor, false);
                            int claimed =
                                    jdbc.update(
                                            "update sys.imp_job set status='IMPORTING', started_at=?,updated_at=?,updated_by=?,version=version+1 where id=? and version=? and status='VALIDATED'",
                                            OffsetDateTime.now(clock),
                                            OffsetDateTime.now(clock),
                                            actor,
                                            id,
                                            version);
                            if (claimed != 1) throw new BizException(ImportErrors.STATE_CONFLICT);
                            return current;
                        });
        var def = definition(job.code());
        try {
            var source = files.content(job.source(), false).content();
            var hash = ImportFingerprint.source(source);
            if (job.sourceHash() != null && !hash.equals(job.sourceHash()))
                throw new BizException(ImportErrors.STATE_CONFLICT);
            var rows = workbook.read(source, def.columns(job.params()));
            List<UpsertResult> results = new ArrayList<>();
            for (int offset = 0; offset < rows.size(); offset += BATCH_SIZE) {
                var batch = rows.subList(offset, Math.min(offset + BATCH_SIZE, rows.size()));
                var committed =
                        transactions.execute(
                                tx -> {
                                    if (!actor.equals(actor()))
                                        throw new BizException(
                                                CommonErrors.AUTHENTICATION_REQUIRED);
                                    require(def, actor);
                                    var context =
                                            context(
                                                    def,
                                                    rows,
                                                    job.params(),
                                                    actor,
                                                    id,
                                                    hash,
                                                    job.rowFiles(),
                                                    true);
                                    List<UpsertResult> written = new ArrayList<>();
                                    for (var row : batch)
                                        written.add(
                                                execute(
                                                        def,
                                                        row,
                                                        context,
                                                        job.intents().get(key(row))));
                                    int replayed =
                                            (int)
                                                    written.stream()
                                                            .filter(UpsertResult::replayed)
                                                            .count();
                                    int created =
                                            (int)
                                                    written.stream()
                                                            .filter(UpsertResult::created)
                                                            .count();
                                    jdbc.update(
                                            "update sys.imp_job set created_rows=created_rows+?,updated_rows=updated_rows+?,replayed_rows=replayed_rows+?,updated_at=?,version=version+1 where id=? and status='IMPORTING'",
                                            created,
                                            written.size() - created - replayed,
                                            replayed,
                                            OffsetDateTime.now(clock),
                                            id);
                                    return written;
                                });
                results.addAll(committed);
            }
            byte[] output = resultWorkbook(rows, results);
            transactions.executeWithoutResult(
                    tx -> {
                        UUID file = store(id, output, "import-results.xlsx");
                        jdbc.update(
                                "update sys.imp_job set status='DONE',result_file_id=?,finished_at=?,updated_at=?,version=version+1 where id=? and status='IMPORTING'",
                                file,
                                OffsetDateTime.now(clock),
                                OffsetDateTime.now(clock),
                                id);
                        audit.log(
                                new AuditCommand(
                                        "CONFIG",
                                        "imports.confirm",
                                        "imports",
                                        null,
                                        id,
                                        actor,
                                        null,
                                        "导入完成",
                                        Map.of("rows", rows.size())));
                    });
        } catch (RuntimeException failure) {
            // 分批事务已经回滚；不保存异常正文，避免泄漏行内容、凭据或 SQL。
            transactions.executeWithoutResult(
                    tx ->
                            jdbc.update(
                                    "update sys.imp_job set status='FAILED',failed_rows=total_rows-created_rows-updated_rows-replayed_rows,finished_at=?,updated_at=?,version=version+1 where id=? and status='IMPORTING'",
                                    OffsetDateTime.now(clock),
                                    OffsetDateTime.now(clock),
                                    id));
            if (failure instanceof RowConflict conflict) {
                transactions.executeWithoutResult(
                        tx -> {
                            saveErrors(id, conflict.row, conflict.errors);
                            if (def instanceof ImportIssueReview reviewer) {
                                var input = reviewer.issueSource(conflict.row, job.params());
                                jdbc.update(
                                        "update sys.imp_job set row_intents=jsonb_set(row_intents,array[?,'issueSource'],?::jsonb) where id=? and status='FAILED'",
                                        key(conflict.row),
                                        mapper.writeValueAsString(input),
                                        id);
                            }
                            jdbc.update(
                                    "update sys.imp_job set error_rows=1 where id=? and status='FAILED'",
                                    id);
                        });
                // 即使存储回执失败，已提交批次、失败状态和定位信息也必须保留。
                try {
                    transactions.executeWithoutResult(
                            tx -> {
                                var source = files.content(job.source(), false).content();
                                var output =
                                        workbook.errors(
                                                source,
                                                Map.of(
                                                        ImportRowKey.of(conflict.row),
                                                        conflict.errors));
                                var errorFile = store(id, output, "import-errors.xlsx");
                                jdbc.update(
                                        "update sys.imp_job set error_file_id=? where id=? and status='FAILED'",
                                        errorFile,
                                        id);
                            });
                } catch (RuntimeException unavailable) {
                    // 保留可在线核对的行级原因，不输出文件名或异常详情。
                }
            }
        }
        return job(id);
    }

    @Transactional(readOnly = true)
    public ImportJobView job(UUID id) {
        UUID actor = actor();
        var job = owned(id, actor);
        var def = definition(job.code());
        require(def, actor);
        var review = issueSource.review(def, actor, id, job.sourceHash(), job.errors());
        var issues =
                jdbc.query(
                        "select sheet_name,row_no,column_key,message from sys.imp_error where job_id=? order by sheet_name,row_no,column_key,id limit ?",
                        (rs, n) ->
                                new ImportJobView.RowIssue(
                                        rs.getString(1),
                                        rs.getInt(2),
                                        // 无法核对时仅定位整行，字段名也不能区分无权与查无对象。
                                        review.readable() ? rs.getString(3) : null,
                                        review.readable()
                                                ? review.notes()
                                                                .getOrDefault(
                                                                        new ImportDef.IssuePosition(
                                                                                rs.getString(1),
                                                                                rs.getInt(2)),
                                                                        "")
                                                        + rs.getString(4)
                                                : "无法核对相关记录，请核对原表和查看范围后重新预校验"),
                        id,
                        PREVIEW_SIZE);
        return jdbc.queryForObject(
                "select status,version,total_rows,error_rows,created_rows,updated_rows,failed_rows,replayed_rows,error_file_id,result_file_id,preview::text from sys.imp_job where id=?",
                (rs, n) -> {
                    String status = rs.getString("status");
                    List<ImportRow> preview =
                            mapper.readValue(rs.getString("preview"), new TypeReference<>() {});
                    return new ImportJobView(
                            id,
                            job.code(),
                            status,
                            statusName(status),
                            rs.getInt("version"),
                            rs.getInt("total_rows"),
                            rs.getInt("error_rows"),
                            rs.getInt("created_rows"),
                            rs.getInt("updated_rows"),
                            rs.getInt("failed_rows"),
                            rs.getInt("replayed_rows"),
                            job.count("CREATED"),
                            job.count("UPDATED"),
                            job.count("REPLAYED"),
                            issues,
                            review.readable() ? rs.getObject("error_file_id", UUID.class) : null,
                            review.readable() ? rs.getObject("result_file_id", UUID.class) : null,
                            review.readable() ? preview : List.of(),
                            review.readable()
                                            && status.equals("VALIDATED")
                                            && rs.getInt("error_rows") == 0
                                    ? def.supportsMasterReview()
                                                    && (job.count("CREATED") > 0
                                                            || job.count("UPDATED") > 0)
                                            ? List.of(
                                                    new ImportJobView.Action(
                                                            "submit-review", "提交设备组核对"),
                                                    new ImportJobView.Action("confirm", "确认导入"))
                                            : List.of(new ImportJobView.Action("confirm", "确认导入"))
                                    : List.of());
                },
                id);
    }

    public FilePayload errors(UUID id) {
        var job = job(id);
        if (job.errorFileId() == null) throw new BizException(ImportErrors.NOT_FOUND);
        return files.content(job.errorFileId(), false);
    }

    private UUID store(UUID job, byte[] content, String name) {
        var file = files.upload(new ImportOutputFile(content, name), "IMPORT");
        files.attachPrivate(file.id(), "IMPORT_JOB", job, "IMPORT");
        return file.id();
    }

    private Job owned(UUID id, UUID actor) {
        var jobs =
                jdbc.query(
                        "select def_code,params::text,source_file_id,status,version,error_rows,row_file_ids::text,source_sha256,row_intents::text from sys.imp_job where id=? and created_by=?",
                        (rs, n) -> {
                            Map<String, Object> params =
                                    mapper.readValue(
                                            rs.getString("params"), new TypeReference<>() {});
                            Map<String, List<UUID>> stored =
                                    mapper.readValue(
                                            rs.getString("row_file_ids"), new TypeReference<>() {});
                            Map<ImportRowKey, List<UUID>> rowFiles = new HashMap<>();
                            stored.forEach(
                                    (key, value) -> {
                                        var parts = key.split(":");
                                        rowFiles.put(
                                                new ImportRowKey(
                                                        Integer.parseInt(parts[0]),
                                                        Integer.parseInt(parts[1])),
                                                value);
                                    });
                            return new Job(
                                    rs.getString("def_code"),
                                    params,
                                    rs.getObject("source_file_id", UUID.class),
                                    rs.getString("status"),
                                    rs.getInt("version"),
                                    rs.getInt("error_rows"),
                                    rowFiles,
                                    rs.getString("source_sha256"),
                                    mapper.readValue(
                                            rs.getString("row_intents"),
                                            new TypeReference<Map<String, Intent>>() {}));
                        },
                        id,
                        actor);
        if (jobs.size() != 1) throw new BizException(ImportErrors.NOT_FOUND);
        return jobs.getFirst();
    }

    private record Job(
            String code,
            Map<String, Object> params,
            UUID source,
            String status,
            int version,
            int errors,
            Map<ImportRowKey, List<UUID>> rowFiles,
            String sourceHash,
            Map<String, Intent> intents) {
        int count(String action) {
            return (int) intents.values().stream().filter(i -> action.equals(i.action())).count();
        }
    }

    private ImportDef definition(String code) {
        var def = definitions.get(code);
        if (def == null) throw new BizException(ImportErrors.NOT_FOUND);
        return def;
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user))
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return user.userId();
    }

    private boolean allowed(ImportDef def, UUID actor) {
        return !def.requiredPermissions().isEmpty()
                && def.requiredPermissions().stream().allMatch(p -> permissions.has(actor, p));
    }

    private void require(ImportDef def, UUID actor) {
        if (!allowed(def, actor)) throw new BizException(ImportErrors.PERMISSION_DENIED);
    }

    private void validateParams(ImportDef def, Map<String, Object> params) {
        var declared = def.params().stream().map(ImportParam::code).collect(Collectors.toSet());
        if (!declared.containsAll(params.keySet())
                || def.params().stream()
                        .anyMatch(
                                p ->
                                        p.required()
                                                && (params.get(p.code()) == null
                                                        || params.get(p.code())
                                                                .toString()
                                                                .isBlank())))
            throw new BizException(CommonErrors.BAD_REQUEST);
    }

    private String statusName(String status) {
        return switch (status) {
            case "VALIDATED" -> "预校验完成";
            case "IMPORTING" -> "导入中";
            case "DONE" -> "已完成";
            case "FAILED" -> "失败";
            case "CANCELLED" -> "已取消";
            default -> "预校验中";
        };
    }

    private String limited(String text) {
        return text.length() > ERROR_MESSAGE_LIMIT
                ? text.substring(0, ERROR_MESSAGE_LIMIT)
                : text; // hardcode-ok: imp_error.message 列长
    } // hardcode-ok: imp_error.message 数据库列长度

    private byte[] resultWorkbook(List<ImportRow> rows, List<UpsertResult> results) {
        try (var book = new XSSFWorkbook();
                var out = new ByteArrayOutputStream()) {
            var sheet = book.createSheet("results");
            var header = sheet.createRow(0);
            var keys = new TreeSet<String>();
            results.forEach(r -> keys.addAll(r.generatedValues().keySet()));
            List<String> columns =
                    new ArrayList<>(List.of("sheetIndex", "rowNumber", "id", "created"));
            columns.addAll(keys);
            for (int c = 0; c < columns.size(); c++)
                header.createCell(c).setCellValue(columns.get(c));
            for (int i = 0; i < results.size(); i++) {
                var row = sheet.createRow(i + 1);
                var value = results.get(i);
                var source = rows.get(i);
                row.createCell(0).setCellValue(source.sheetIndex());
                row.createCell(1).setCellValue(source.rowNumber());
                row.createCell(2).setCellValue(value.id().toString());
                row.createCell(3).setCellValue(value.created());
                for (int c = 4; c < columns.size(); c++)
                    row.createCell(c)
                            .setCellValue(
                                    Objects.toString(
                                            value.generatedValues().get(columns.get(c)), ""));
            }
            book.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new BizException(ImportErrors.WORKBOOK_INVALID);
        }
    }
}
