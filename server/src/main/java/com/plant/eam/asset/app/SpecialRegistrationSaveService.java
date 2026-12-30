package com.plant.eam.asset.app;

import com.plant.eam.asset.api.SpecialRegistrationRef;
import com.plant.eam.asset.domain.SpecialRegistrationDates;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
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

/**
 * WP-2.4/Q-572：特种设备登记内部保存；复用Q-568资格与Q-572值协调器，不重建历史解析/共享锁/REF-FILE资格。 B01第8节：GET、PUT
 * /api/v1/asset/equipments/{id}/special-reg。本切片只做内部保存，后续再开放PUT。
 */
@Service
@NoDataScope(
        reason = "Q-572/Q-568：固定edit/父WRITE/version行锁后按ID写自有父与登记；模板/历史/REF/FILE经拥有方API，保存前后与提交终态复核")
public class SpecialRegistrationSaveService {
    // hardcode-ok: B01第9节登记列容量（reg_cert_no/register_code/device_code/internal_no各60、inspection_org
    // 200、inspection_conclusion 100、safety_grade 10）。
    private static final int CODE_LIMIT = 60;
    private static final int ORG_LIMIT = 200;
    private static final int CONCLUSION_LIMIT = 100;
    private static final int GRADE_LIMIT = 10;

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.context.ApplicationEventPublisher publisher;

    private final SpecialRegistrationValuesCoordinator coordinator;
    private final FileBusinessReferenceApi files;
    private final AuditApi audit;
    private final Ids ids;
    private final Clock clock;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public SpecialRegistrationSaveService(
            SpecialRegistrationValuesCoordinator coordinator,
            FileBusinessReferenceApi files,
            AuditApi audit,
            Ids ids,
            Clock clock,
            JdbcTemplate jdbc,
            ObjectMapper mapper) {
        this.coordinator = coordinator;
        this.files = files;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public record Command(
            Integer parentVersion,
            UUID templateVersion,
            String regCertNo,
            String registerCode,
            String deviceCode,
            String internalNo,
            String inspectionOrg,
            LocalDate lastInspectionDate,
            String inspectionConclusion,
            Integer inspectionCycleMonths,
            LocalDate submittedNextDate,
            boolean nextDateManual,
            String safetyGrade,
            JsonNode attrs) {
        public Command {
            attrs = attrs == null ? null : attrs.deepCopy();
        }

        @Override
        public JsonNode attrs() {
            return attrs == null ? null : attrs.deepCopy();
        }
    }

    @Transactional
    public SpecialRegistrationRef save(UUID equipmentId, Command cmd) {
        if (equipmentId == null || cmd == null) throw new BizException(CommonErrors.BAD_REQUEST);
        if (cmd.parentVersion() == null || cmd.parentVersion() < 0)
            throw new BizException(CommonErrors.BAD_REQUEST);
        bound(cmd.regCertNo(), CODE_LIMIT);
        bound(cmd.registerCode(), CODE_LIMIT);
        bound(cmd.deviceCode(), CODE_LIMIT);
        bound(cmd.internalNo(), CODE_LIMIT);
        bound(cmd.inspectionOrg(), ORG_LIMIT);
        bound(cmd.inspectionConclusion(), CONCLUSION_LIMIT);
        bound(cmd.safetyGrade(), GRADE_LIMIT);
        // 规格：Q-572 复用资格/旧源/模板共享锁/REF-FILE资格。
        var prepared =
                coordinator.prepare(
                        equipmentId, cmd.parentVersion(), cmd.templateVersion(), cmd.attrs());
        // 规格：Q-562 周期与下次日期合同。
        LocalDate next =
                SpecialRegistrationDates.resolve(
                        cmd.lastInspectionDate(),
                        cmd.inspectionCycleMonths(),
                        cmd.nextDateManual(),
                        cmd.submittedNextDate());
        JsonNode preservedBefore = preserved(equipmentId);
        var principal =
                (UserPrincipal)
                        SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        UUID actor = principal.userId();
        JsonNode values = prepared.values();
        String valuesJson = values == null ? null : values.toString();
        var at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        UUID registrationId =
                write(equipmentId, actor, at, cmd, next, valuesJson, prepared.templateVersionId());
        int nextVersion = Math.addExact(cmd.parentVersion(), 1);
        if (jdbc.update(
                        "update asset.equipment set updated_at=?,updated_by=?,version=version+1 where id=? and version=?",
                        at,
                        actor,
                        equipmentId,
                        cmd.parentVersion())
                != 1) throw changed();
        prepared.verify(nextVersion);
        if (!preservedBefore.equals(preserved(equipmentId))) throw changed();
        JsonNode frozen = snapshot(equipmentId);
        // 规格：Q-570 FILE真实绑定，绑后与每次审计后复核。
        for (UUID file : prepared.fileIds()) {
            if (!file.equals(files.bind(file, "EQUIPMENT", equipmentId))) throw denied();
            recheck(equipmentId, prepared, frozen, nextVersion);
        }
        recheck(equipmentId, prepared, frozen, nextVersion);
        var details = new LinkedHashMap<String, Object>();
        details.put("equipmentId", equipmentId);
        details.put("registrationId", registrationId);
        if (cmd.templateVersion() != null) details.put("templateVersionId", cmd.templateVersion());
        if (cmd.regCertNo() != null) details.put("regCertNo", cmd.regCertNo());
        if (next != null) details.put("nextInspectionDate", next.toString());
        UUID receipt =
                audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.equipment.save-special-registration",
                                "asset",
                                "EQUIPMENT",
                                equipmentId,
                                actor,
                                principal.getUsername(),
                                "保存特种设备登记",
                                details));
        // 拒绝空回执：审计必须实际落库并返回回执。
        if (receipt == null) throw denied();
        recheck(equipmentId, prepared, frozen, nextVersion);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw denied();
                        recheck(equipmentId, prepared, frozen, nextVersion);
                    }
                });
        var saved = ref(equipmentId);
        if (publisher != null)
            publisher.publishEvent(
                    new com.plant.eam.asset.api.RegistrationRecorded(
                            equipmentId, registrationId, saved.version()));
        return saved;
    }

    private UUID write(
            UUID equipmentId,
            UUID actor,
            OffsetDateTime at,
            Command cmd,
            LocalDate next,
            String valuesJson,
            UUID templateVersionId) {
        var rows =
                jdbc.queryForList(
                        "select id, version from asset.special_equipment_reg where equipment_id=?",
                        equipmentId);
        if (rows.isEmpty()) {
            UUID id = ids.newId();
            jdbc.update(
                    "insert into asset.special_equipment_reg(id,created_at,created_by,equipment_id,reg_cert_no,register_code,device_code,internal_no,inspection_org,last_inspection_date,inspection_conclusion,inspection_cycle_months,next_inspection_date,next_date_manual,safety_grade,attrs,attr_version_id) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,cast(? as jsonb),?)",
                    id,
                    at,
                    actor,
                    equipmentId,
                    cmd.regCertNo(),
                    cmd.registerCode(),
                    cmd.deviceCode(),
                    cmd.internalNo(),
                    cmd.inspectionOrg(),
                    cmd.lastInspectionDate(),
                    cmd.inspectionConclusion(),
                    cmd.inspectionCycleMonths(),
                    next,
                    cmd.nextDateManual(),
                    cmd.safetyGrade(),
                    valuesJson,
                    templateVersionId);
            return id;
        }
        if (rows.size() != 1) throw changed();
        int version = ((Number) rows.getFirst().get("version")).intValue();
        int updated =
                jdbc.update(
                        "update asset.special_equipment_reg set updated_at=?,updated_by=?,version=version+1,reg_cert_no=?,register_code=?,device_code=?,internal_no=?,inspection_org=?,last_inspection_date=?,inspection_conclusion=?,inspection_cycle_months=?,next_inspection_date=?,next_date_manual=?,safety_grade=?,attrs=cast(? as jsonb),attr_version_id=? where equipment_id=? and version=?",
                        at,
                        actor,
                        cmd.regCertNo(),
                        cmd.registerCode(),
                        cmd.deviceCode(),
                        cmd.internalNo(),
                        cmd.inspectionOrg(),
                        cmd.lastInspectionDate(),
                        cmd.inspectionConclusion(),
                        cmd.inspectionCycleMonths(),
                        next,
                        cmd.nextDateManual(),
                        cmd.safetyGrade(),
                        valuesJson,
                        templateVersionId,
                        equipmentId,
                        version);
        if (updated != 1) throw changed();
        return ((UUID) rows.getFirst().get("id"));
    }

    private void recheck(
            UUID equipmentId,
            SpecialRegistrationValuesCoordinator.Prepared prepared,
            JsonNode frozen,
            int parentVersion) {
        prepared.verify(parentVersion);
        if (!frozen.equals(snapshot(equipmentId))) throw changed();
    }

    private void bound(String value, int limit) {
        if (value != null && value.length() > limit)
            throw new BizException(CommonErrors.BAD_REQUEST);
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

    private JsonNode snapshot(UUID id) {
        var result = mapper.createObjectNode();
        result.set(
                "equipment",
                mapper.readTree(
                        jdbc.queryForObject(
                                "select to_jsonb(e) from asset.equipment e where id=?",
                                String.class,
                                id)));
        var registration = registration(id);
        if (registration == null) result.putNull("registration");
        else result.set("registration", registration);
        return result;
    }

    private JsonNode registration(UUID id) {
        var rows =
                jdbc.query(
                        "select to_jsonb(r) from asset.special_equipment_reg r where equipment_id=?",
                        (rs, n) -> mapper.readTree(rs.getString(1)),
                        id);
        if (rows.size() > 1) throw changed();
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private SpecialRegistrationRef ref(UUID equipmentId) {
        return jdbc.queryForObject(
                "select * from asset.special_equipment_reg where equipment_id=?",
                (rs, n) ->
                        new SpecialRegistrationRef(
                                rs.getObject("id", UUID.class),
                                rs.getObject("equipment_id", UUID.class),
                                rs.getString("reg_cert_no"),
                                rs.getString("register_code"),
                                rs.getString("device_code"),
                                rs.getString("internal_no"),
                                rs.getString("inspection_org"),
                                rs.getObject("last_inspection_date", LocalDate.class),
                                rs.getString("inspection_conclusion"),
                                rs.getObject("inspection_cycle_months", Integer.class),
                                rs.getObject("next_inspection_date", LocalDate.class),
                                rs.getBoolean("next_date_manual"),
                                rs.getString("safety_grade"),
                                rs.getString("attrs") == null
                                        ? null
                                        : mapper.readTree(rs.getString("attrs")),
                                rs.getObject("attr_version_id", UUID.class),
                                rs.getInt("version")),
                equipmentId);
    }

    private BizException changed() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}
