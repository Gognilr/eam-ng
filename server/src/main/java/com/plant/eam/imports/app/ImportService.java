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
            var context = new ImportContext(params, actor, Map.of(), fileIds);
            rowErrors.addAll(def.validate(row, context).errors());
            if (!rowErrors.isEmpty()) errors.put(ImportRowKey.of(row), List.copyOf(rowErrors));
        }
        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        Map<String, List<UUID>> storedFiles = new LinkedHashMap<>();
        fileIds.forEach(
                (key, value) -> storedFiles.put(key.sheetIndex() + ":" + key.rowNumber(), value));
        jdbc.update(
                "insert into sys.imp_job(id,created_at,created_by,updated_at,updated_by,def_code,params,source_file_id,status,total_rows,error_rows,preview,row_file_ids) values (?,?,?,?,?,?,?::jsonb,?,'VALIDATED',?,?,?::jsonb,?::jsonb)",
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
                mapper.writeValueAsString(storedFiles));
        files.attachPrivate(sourceFileId, "IMPORT_JOB", id, "IMPORT");
        if (!errors.isEmpty()) {
            for (var row : rows)
                for (var error : errors.getOrDefault(ImportRowKey.of(row), List.of()))
                    jdbc.update(
                            "insert into sys.imp_error(id,job_id,sheet_name,row_no,column_key,message) values (?,?,?,?,?,?)",
                            ids.newId(),
                            id,
                            row.sheetName(),
                            row.rowNumber(),
                            error.columnKey(),
                            limited(error.message()));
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
        var context = new ImportContext(job.params(), actor, Map.of(), job.rowFiles());
        try {
            var rows =
                    workbook.read(
                            files.content(job.source(), false).content(),
                            def.columns(job.params()));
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
                                    List<UpsertResult> written = new ArrayList<>();
                                    for (var row : batch) {
                                        if (!def.validate(row, context).valid())
                                            throw new BizException(ImportErrors.STATE_CONFLICT);
                                        written.add(
                                                Objects.requireNonNull(def.upsert(row, context)));
                                    }
                                    int created =
                                            (int)
                                                    written.stream()
                                                            .filter(UpsertResult::created)
                                                            .count();
                                    jdbc.update(
                                            "update sys.imp_job set created_rows=created_rows+?,updated_rows=updated_rows+?,updated_at=?,version=version+1 where id=? and status='IMPORTING'",
                                            created,
                                            written.size() - created,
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
                                    "update sys.imp_job set status='FAILED',failed_rows=total_rows-created_rows-updated_rows,finished_at=?,updated_at=?,version=version+1 where id=? and status='IMPORTING'",
                                    OffsetDateTime.now(clock),
                                    OffsetDateTime.now(clock),
                                    id));
        }
        return job(id);
    }

    @Transactional(readOnly = true)
    public ImportJobView job(UUID id) {
        UUID actor = actor();
        var job = owned(id, actor);
        var def = definition(job.code());
        require(def, actor);
        return jdbc.queryForObject(
                "select status,version,total_rows,error_rows,created_rows,updated_rows,failed_rows,error_file_id,result_file_id,preview::text from sys.imp_job where id=?",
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
                            rs.getObject("error_file_id", UUID.class),
                            rs.getObject("result_file_id", UUID.class),
                            preview,
                            status.equals("VALIDATED") && rs.getInt("error_rows") == 0
                                    ? List.of(new ImportJobView.Action("confirm", "确认导入"))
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
                        "select def_code,params::text,source_file_id,status,version,error_rows,row_file_ids::text from sys.imp_job where id=? and created_by=?",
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
                                    rowFiles);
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
            Map<ImportRowKey, List<UUID>> rowFiles) {}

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
