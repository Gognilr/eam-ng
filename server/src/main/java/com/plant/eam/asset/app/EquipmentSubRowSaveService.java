package com.plant.eam.asset.app;

import com.plant.eam.attr.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.file.api.FileBusinessReferenceApi;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
@NoDataScope(reason = "Q-516/534：固定edit/父WRITE/version行锁，参数及目标经拥有方API；仅绑定自有父/修订/行，完整审计及提交终态复核")
public class EquipmentSubRowSaveService {
    // hardcode-ok: B01子表编码数据库容量。
    private static final int CODE_LIMIT = 64;
    private final JdbcTemplate jdbc;
    private final EquipmentStatusWriteGuard guard;
    private final EquipmentValuesService values;
    private final ClassScopedValuesApi templates;
    private final FileBusinessReferenceApi files;
    private final AuditApi audit;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;

    public EquipmentSubRowSaveService(
            JdbcTemplate jdbc,
            EquipmentStatusWriteGuard guard,
            EquipmentValuesService values,
            ClassScopedValuesApi templates,
            FileBusinessReferenceApi files,
            AuditApi audit,
            Ids ids,
            Clock clock,
            ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.guard = guard;
        this.values = values;
        this.templates = templates;
        this.files = files;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
    }

    public record Row(UUID sourceRowId, JsonNode data) {
        public Row {
            data = data == null ? null : data.deepCopy();
        }

        @Override
        public JsonNode data() {
            return data == null ? null : data.deepCopy();
        }
    }

    public record Saved(
            UUID equipmentId, int version, UUID revisionId, int revisionNo, List<UUID> rowIds) {
        public Saved {
            rowIds = List.copyOf(rowIds);
        }
    }

    @Transactional
    public Saved save(UUID id, String code, Integer version, UUID templateVersion, List<Row> rows) {
        var locked = guard.lockForEdit(id, version);
        if (code == null
                || code.isBlank()
                || code.length() > CODE_LIMIT
                || templateVersion == null
                || rows == null
                || rows.stream().anyMatch(Objects::isNull))
            throw new BizException(CommonErrors.BAD_REQUEST);
        var input = List.copyOf(rows);
        var sourceIds = new HashSet<UUID>();
        for (var row : input) {
            if (row.data() == null || !row.data().isObject())
                throw new BizException(CommonErrors.BAD_REQUEST);
            if (row.sourceRowId() != null) {
                if (!sourceIds.add(row.sourceRowId()))
                    throw new BizException(CommonErrors.BAD_REQUEST);
                // 不依赖事务源缓存判定新命令的原行资格；此前修订的行不能再次借用。
                Integer count =
                        jdbc.queryForObject(
                                """
                    select count(*) from asset.equipment_sub_row r
                    where r.id=? and r.equipment_id=? and r.subtable_code=?
                    and r.revision_id is not distinct from (select h.id from asset.equipment_sub_revision h
                        where h.equipment_id=r.equipment_id and h.subtable_code=r.subtable_code order by h.revision_no desc limit 1)
                    """,
                                Integer.class,
                                row.sourceRowId(),
                                id,
                                code);
                if (!Integer.valueOf(1).equals(count))
                    throw new BizException(CommonErrors.NOT_FOUND);
            }
        }
        JsonNode original = preserved(id), history = history(id, null);
        var template =
                templates.requireSubtable(locked.equipment().classId(), templateVersion, code);
        var validated = new ArrayList<ClassScopedValuesResult>();
        for (var row : input)
            validated.add(
                    values.subRow(
                            id, version, code, row.sourceRowId(), templateVersion, row.data()));
        authorize(locked, version);
        if (!original.equals(preserved(id)) || !history.equals(history(id, null))) throw changed();
        UUID revision = ids.newId();
        int number =
                Math.addExact(
                        jdbc.queryForObject(
                                "select coalesce(max(revision_no),0) from asset.equipment_sub_revision where equipment_id=? and subtable_code=?",
                                Integer.class,
                                id,
                                code),
                        1);
        var at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        jdbc.update(
                "insert into asset.equipment_sub_revision(id,created_at,created_by,equipment_id,subtable_code,revision_no,attr_version_id,row_count) values(?,?,?,?,?,?,?,?)",
                revision,
                at,
                locked.actorId(),
                id,
                code,
                number,
                templateVersion,
                input.size());
        var rowIds = new ArrayList<UUID>();
        for (int index = 0; index < input.size(); index++) {
            UUID rowId = ids.newId();
            rowIds.add(rowId);
            jdbc.update(
                    "insert into asset.equipment_sub_row(id,created_at,created_by,equipment_id,subtable_code,row_no,data,attr_version_id,revision_id) values(?,?,?,?,?,?,cast(? as jsonb),?,?)",
                    rowId,
                    at,
                    locked.actorId(),
                    id,
                    code,
                    index + 1,
                    validated.get(index).values().toString(),
                    templateVersion,
                    revision);
        }
        if (jdbc.update(
                        "update asset.equipment set updated_at=?,updated_by=?,version=version+1 where id=? and version=?",
                        at,
                        locked.actorId(),
                        id,
                        version)
                != 1) throw changed();
        int next = Math.addExact(version, 1);
        authorize(locked, next);
        if (!original.equals(preserved(id)) || !history.equals(history(id, revision)))
            throw changed();
        JsonNode frozen = snapshot(id);
        var fileIds = new TreeSet<UUID>();
        for (var row : validated)
            for (var field : row.referenceValues().getOrDefault("FILE", Map.of()).values())
                for (var file : field) fileIds.add(UUID.fromString(file.asString()));
        for (UUID file : fileIds) {
            if (!file.equals(files.bind(file, "EQUIPMENT", id)))
                throw new BizException(CommonErrors.ACCESS_DENIED);
            recheck(locked, next, code, templateVersion, input, validated, template, frozen);
        }
        recheck(locked, next, code, templateVersion, input, validated, template, frozen);
        var principal =
                (UserPrincipal)
                        SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "asset.equipment.save-sub-rows",
                        "asset",
                        "EQUIPMENT",
                        id,
                        locked.actorId(),
                        principal.getUsername(),
                        "保存设备子表修订",
                        Map.of(
                                "subtableCode",
                                code,
                                "revisionId",
                                revision,
                                "revisionNo",
                                number,
                                "rowCount",
                                input.size(),
                                "templateVersionId",
                                templateVersion)));
        recheck(locked, next, code, templateVersion, input, validated, template, frozen);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw new BizException(CommonErrors.ACCESS_DENIED);
                        recheck(
                                locked,
                                next,
                                code,
                                templateVersion,
                                input,
                                validated,
                                template,
                                frozen);
                    }
                });
        return new Saved(id, next, revision, number, rowIds);
    }

    private void authorize(EquipmentStatusWriteGuard.LockedEquipment original, int version) {
        var current = guard.lockForEdit(original.equipment().id(), version);
        if (!original.actorId().equals(current.actorId())
                || !original.equipment().classId().equals(current.equipment().classId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private void recheck(
            EquipmentStatusWriteGuard.LockedEquipment locked,
            int version,
            String code,
            UUID templateVersion,
            List<Row> rows,
            List<ClassScopedValuesResult> validated,
            TemplateVersionRef template,
            JsonNode frozen) {
        UUID id = locked.equipment().id();
        authorize(locked, version);
        if (!frozen.equals(snapshot(id))) throw changed();
        if (!template.equals(
                templates.requireSubtable(locked.equipment().classId(), templateVersion, code)))
            throw changed();
        for (int index = 0; index < rows.size(); index++) {
            var row = rows.get(index);
            if (!validated
                    .get(index)
                    .equals(
                            values.subRow(
                                    id,
                                    version,
                                    code,
                                    row.sourceRowId(),
                                    templateVersion,
                                    row.data()))) throw changed();
        }
        authorize(locked, version);
        if (!frozen.equals(snapshot(id))) throw changed();
    }

    private JsonNode preserved(UUID id) {
        var row =
                (ObjectNode)
                        mapper.readTree(
                                jdbc.queryForObject(
                                        "select to_jsonb(e) from asset.equipment e where id=?",
                                        String.class,
                                        id));
        row.remove(List.of("updated_at", "updated_by", "version", "sync_seq"));
        return row;
    }

    private JsonNode history(UUID id, UUID excluded) {
        var result = mapper.createObjectNode();
        var heads = result.putArray("heads");
        for (String json :
                jdbc.queryForList(
                        "select to_jsonb(h) from asset.equipment_sub_revision h where equipment_id=? and id is distinct from ?::uuid order by id",
                        String.class,
                        id,
                        excluded)) heads.add(mapper.readTree(json));
        var rows = result.putArray("rows");
        for (String json :
                jdbc.queryForList(
                        "select to_jsonb(r) from asset.equipment_sub_row r where equipment_id=? and (?::uuid is null or revision_id is distinct from ?::uuid) order by id",
                        String.class,
                        id,
                        excluded,
                        excluded)) rows.add(mapper.readTree(json));
        return result;
    }

    private JsonNode snapshot(UUID id) {
        var result = mapper.createObjectNode();
        result.set(
                "equipment",
                mapper.readTree(
                        jdbc.queryForObject(
                                "select to_jsonb(e) from asset.equipment e where id=?",
                                String.class,
                                id)));
        result.set("history", history(id, null));
        return result;
    }

    private BizException changed() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }
}
