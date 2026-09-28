package com.plant.eam.org.imports;

import com.plant.eam.common.imports.ImportColumn;
import com.plant.eam.common.imports.ImportContext;
import com.plant.eam.common.imports.ImportDef;
import com.plant.eam.common.imports.ImportFieldError;
import com.plant.eam.common.imports.ImportParam;
import com.plant.eam.common.imports.ImportRow;
import com.plant.eam.common.imports.ImportValueType;
import com.plant.eam.common.imports.RowResult;
import com.plant.eam.common.imports.UpsertResult;
import com.plant.eam.org.app.OrgCatalogService;
import com.plant.eam.org.app.OrgPersonPostService;
import com.plant.eam.org.app.OrgPersonService;
import com.plant.eam.org.app.OrgUnitCommandService;
import com.plant.eam.org.app.OrgUnitView;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** T02 person and one matching appointment row. */
@Component
public class OrgPersonImportDef implements ImportDef {

    private static final List<String> PERMISSIONS = List.of("sys:person:edit", "sys:org:edit");
    private final OrgUnitCommandService unitService;
    private final OrgCatalogService catalogService;
    private final OrgPersonService personService;
    private final OrgPersonPostService personPostService;

    public OrgPersonImportDef(
            OrgUnitCommandService unitService,
            OrgCatalogService catalogService,
            OrgPersonService personService,
            OrgPersonPostService personPostService) {
        this.unitService = unitService;
        this.catalogService = catalogService;
        this.personService = personService;
        this.personPostService = personPostService;
    }

    @Override
    public String code() {
        return "T02_PERSON";
    }

    @Override
    public String name() {
        return "人员和任职";
    }

    @Override
    public List<ImportParam> params() {
        return List.of();
    }

    @Override
    public List<ImportColumn> columns(Map<String, Object> params) {
        return List.of(
                OrgImportSupport.column("empNo", "工号", ImportValueType.CODE, true, null),
                OrgImportSupport.column("name", "姓名", ImportValueType.TEXT, true, null),
                OrgImportSupport.column(
                        "personType", "人员类型", ImportValueType.CODE, true, "EMPLOYEE 或 RESIDENT"),
                OrgImportSupport.column("orgUnitCode", "所属组织编码", ImportValueType.CODE, true, null),
                OrgImportSupport.column("postCode", "岗位编码", ImportValueType.CODE, true, null),
                OrgImportSupport.column("dutyCode", "职务编码", ImportValueType.CODE, true, null),
                OrgImportSupport.column(
                        "specialtyCodes", "专业编码", ImportValueType.CODE, false, "多个编码用英文分号分隔"),
                OrgImportSupport.column("mobile", "手机号", ImportValueType.TEXT, false, null),
                OrgImportSupport.column("startDate", "任职开始日期", ImportValueType.DATE, true, null),
                OrgImportSupport.column("endDate", "任职结束日期", ImportValueType.DATE, false, "空白表示在任"),
                OrgImportSupport.column("primaryPost", "是否主岗", ImportValueType.BOOLEAN, true, null),
                OrgImportSupport.column(
                        "openAccount", "是否开通账号", ImportValueType.BOOLEAN, true, "当前导入不支持 true"));
    }

    @Override
    public List<String> uniqueKey() {
        return List.of("empNo");
    }

    @Override
    public List<String> dependsOn() {
        return List.of("T01_ORG");
    }

    @Override
    public List<String> requiredPermissions() {
        return PERMISSIONS;
    }

    @Override
    public RowResult validate(ImportRow row, ImportContext context) {
        OrgImportSupport.requireOperator(context, requiredPermissions());
        List<ImportFieldError> errors = OrgImportSupport.errors();
        String empNo = OrgImportSupport.requiredText(row, "empNo", "工号", errors);
        OrgImportSupport.requiredText(row, "name", "姓名", errors);
        String personType = OrgImportSupport.requiredText(row, "personType", "人员类型", errors);
        String orgCode = OrgImportSupport.requiredText(row, "orgUnitCode", "所属组织编码", errors);
        String postCode = OrgImportSupport.requiredText(row, "postCode", "岗位编码", errors);
        String dutyCode = OrgImportSupport.requiredText(row, "dutyCode", "职务编码", errors);
        List<String> specialties = OrgImportSupport.codes(row, "specialtyCodes", errors);
        LocalDate startDate = OrgImportSupport.date(row, "startDate", "任职开始日期", true, errors);
        LocalDate endDate = OrgImportSupport.date(row, "endDate", "任职结束日期", false, errors);
        Boolean primary = OrgImportSupport.bool(row, "primaryPost", "是否主岗", true, errors);
        Boolean openAccount = OrgImportSupport.bool(row, "openAccount", "是否开通账号", true, errors);
        if (personType != null && !List.of("EMPLOYEE", "RESIDENT").contains(personType)) {
            errors.add(new ImportFieldError("personType", "人员类型编码无效"));
        }
        if (Boolean.TRUE.equals(openAccount)) {
            errors.add(new ImportFieldError("openAccount", "当前版本不支持通过导入开通账号"));
        }
        if (startDate != null && endDate != null && endDate.isBefore(startDate)) {
            errors.add(new ImportFieldError("endDate", "任职结束日期不能早于开始日期"));
        }
        if (empNo == null || orgCode == null || postCode == null || dutyCode == null) {
            return OrgImportSupport.result(errors);
        }

        OrgUnitView unit =
                unitService.list(false).stream()
                        .filter(candidate -> candidate.code().equals(orgCode))
                        .findFirst()
                        .orElse(null);
        if (unit == null) {
            errors.add(new ImportFieldError("orgUnitCode", "所属组织编码不存在或已停用"));
        }
        boolean dutyEnabled =
                catalogService.duties(false).stream()
                        .anyMatch(duty -> duty.code().equals(dutyCode));
        if (!dutyEnabled) {
            errors.add(new ImportFieldError("dutyCode", "职务编码不存在或已停用"));
        }
        OrgCatalogService.OrgPostView post =
                unit == null
                        ? null
                        : catalogService.posts(unit.id(), false).stream()
                                .filter(candidate -> candidate.code().equals(postCode))
                                .findFirst()
                                .orElse(null);
        if (post == null) {
            errors.add(new ImportFieldError("postCode", "岗位编码不存在、已停用或不属于所选组织"));
        } else if (!post.dutyCode().equals(dutyCode)) {
            errors.add(new ImportFieldError("dutyCode", "职务编码与岗位目录不一致"));
        }

        OrgPersonService.PersonView existing =
                personService.findByEmployeeNo(empNo, null).orElse(null);
        if (existing != null) {
            if (!"ACTIVE".equals(existing.status())) {
                errors.add(new ImportFieldError("empNo", "离职人员不能通过导入恢复"));
            }
            if (unit != null && !existing.orgUnitId().equals(unit.id())) {
                errors.add(new ImportFieldError("orgUnitCode", "更新现有人员时不能通过导入变更所属组织"));
            }
            if (post != null && startDate != null && primary != null) {
                validateAppointments(existing.id(), post.id(), startDate, endDate, primary, errors);
            }
        }
        return OrgImportSupport.result(errors);
    }

    @Override
    public UpsertResult upsert(ImportRow row, ImportContext context) {
        OrgImportSupport.requireOperator(context, requiredPermissions());
        OrgImportSupport.requireValid(validate(row, context));
        String empNo = OrgImportSupport.text(row, "empNo");
        String name = OrgImportSupport.text(row, "name");
        String personType = OrgImportSupport.text(row, "personType");
        String orgCode = OrgImportSupport.text(row, "orgUnitCode");
        String postCode = OrgImportSupport.text(row, "postCode");
        List<String> specialties =
                OrgImportSupport.codes(row, "specialtyCodes", OrgImportSupport.errors());
        String mobile = OrgImportSupport.text(row, "mobile");
        LocalDate startDate =
                OrgImportSupport.date(row, "startDate", "任职开始日期", true, OrgImportSupport.errors());
        LocalDate endDate =
                OrgImportSupport.date(row, "endDate", "任职结束日期", false, OrgImportSupport.errors());
        boolean primary =
                Boolean.TRUE.equals(
                        OrgImportSupport.bool(
                                row, "primaryPost", "是否主岗", true, OrgImportSupport.errors()));
        OrgUnitView unit =
                unitService.list(false).stream()
                        .filter(candidate -> candidate.code().equals(orgCode))
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("预校验通过后所属组织不可用"));
        OrgCatalogService.OrgPostView post =
                catalogService.posts(unit.id(), false).stream()
                        .filter(candidate -> candidate.code().equals(postCode))
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("预校验通过后岗位不可用"));
        OrgPersonService.PersonView existing =
                personService.findByEmployeeNo(empNo, null).orElse(null);
        boolean created = existing == null;
        OrgPersonService.PersonView person;
        if (created) {
            person =
                    personService.createPerson(
                            new OrgPersonService.PersonCommand(
                                    empNo,
                                    name,
                                    personType,
                                    unit.id(),
                                    specialties,
                                    mobile,
                                    null,
                                    null,
                                    null),
                            null);
        } else {
            person =
                    personService.updatePersonFromImport(
                            existing.id(),
                            new OrgPersonService.PersonUpdateCommand(
                                    existing.version(),
                                    empNo,
                                    name,
                                    personType,
                                    unit.id(),
                                    specialties,
                                    mobile,
                                    existing.photoFileId(),
                                    existing.signatureSampleFileId(),
                                    existing.remark()),
                            null);
        }
        List<OrgPersonPostService.PersonPostView> appointments =
                personPostService.list(person.id(), null);
        List<OrgPersonPostService.PersonPostView> matching =
                appointments.stream()
                        .filter(appointment -> appointment.postId().equals(post.id()))
                        .filter(appointment -> appointment.startDate().equals(startDate))
                        .toList();
        if (matching.size() > 1) {
            throw new IllegalStateException("同一人员存在重复的岗位和生效日期任职");
        }
        OrgPersonPostService.PersonPostCommand appointmentCommand =
                new OrgPersonPostService.PersonPostCommand(
                        person.id(), post.id(), primary, startDate, endDate);
        if (matching.isEmpty()) {
            personPostService.create(appointmentCommand, null);
        } else {
            OrgPersonPostService.PersonPostView appointment = matching.getFirst();
            personPostService.update(
                    appointment.id(), appointment.version(), appointmentCommand, null);
        }
        return new UpsertResult(person.id(), created, Map.of("empNo", person.empNo()));
    }

    private void validateAppointments(
            UUID personId,
            UUID postId,
            LocalDate startDate,
            LocalDate endDate,
            boolean primary,
            List<ImportFieldError> errors) {
        List<OrgPersonPostService.PersonPostView> appointments =
                personPostService.list(personId, null);
        List<OrgPersonPostService.PersonPostView> matching =
                appointments.stream()
                        .filter(appointment -> appointment.postId().equals(postId))
                        .filter(appointment -> appointment.startDate().equals(startDate))
                        .toList();
        if (matching.size() > 1) {
            errors.add(new ImportFieldError("startDate", "同一人员存在重复的岗位和生效日期任职"));
        }
        if (primary) {
            OrgPersonPostService.PersonPostView except =
                    matching.size() == 1 ? matching.getFirst() : null;
            boolean overlap =
                    appointments.stream()
                            .filter(OrgPersonPostService.PersonPostView::primaryPost)
                            .filter(
                                    appointment ->
                                            except == null || !appointment.id().equals(except.id()))
                            .anyMatch(
                                    appointment ->
                                            overlaps(
                                                    startDate,
                                                    endDate,
                                                    appointment.startDate(),
                                                    appointment.endDate()));
            if (overlap) {
                errors.add(new ImportFieldError("primaryPost", "该时段与现有主岗重叠"));
            }
        }
    }

    private boolean overlaps(
            LocalDate leftStart, LocalDate leftEnd, LocalDate rightStart, LocalDate rightEnd) {
        return !leftStart.isAfter(rightEnd == null ? LocalDate.MAX : rightEnd)
                && !rightStart.isAfter(leftEnd == null ? LocalDate.MAX : leftEnd);
    }
}
