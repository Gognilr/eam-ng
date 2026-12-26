package com.plant.eam.org.imports;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.ImportColumn;
import com.plant.eam.common.imports.ImportContext;
import com.plant.eam.common.imports.ImportDef;
import com.plant.eam.common.imports.ImportFieldError;
import com.plant.eam.common.imports.ImportParam;
import com.plant.eam.common.imports.ImportRow;
import com.plant.eam.common.imports.ImportValueType;
import com.plant.eam.common.imports.RowResult;
import com.plant.eam.common.imports.UpsertResult;
import com.plant.eam.org.app.OrgPersonService;
import com.plant.eam.org.app.OrgQualificationService;
import com.plant.eam.org.spi.OrgQualificationAttachmentPort;
import com.plant.eam.org.spi.OrgQualificationLocationAccess;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** T03 qualification import with row-bound file IDs and SPI-based location resolution. */
@Component
public class OrgQualificationImportDef implements ImportDef {

    private static final List<String> PERMISSIONS = List.of("sys:qual:edit");
    private final OrgPersonService personService;
    private final OrgQualificationService qualificationService;
    private final ObjectProvider<OrgQualificationLocationAccess> locationAccess;
    private final ObjectProvider<OrgQualificationAttachmentPort> attachmentProvider;

    public OrgQualificationImportDef(
            OrgPersonService personService,
            OrgQualificationService qualificationService,
            ObjectProvider<OrgQualificationLocationAccess> locationAccess,
            ObjectProvider<OrgQualificationAttachmentPort> attachmentProvider) {
        this.personService = personService;
        this.qualificationService = qualificationService;
        this.locationAccess = locationAccess;
        this.attachmentProvider = attachmentProvider;
    }

    @Override
    public String code() {
        return "T03_QUAL";
    }

    @Override
    public String name() {
        return "资格授权";
    }

    @Override
    public List<ImportParam> params() {
        return List.of();
    }

    @Override
    public List<String> attachmentCategories() {
        return List.of("QUALIFICATION");
    }

    @Override
    public List<ImportColumn> columns(Map<String, Object> params) {
        return List.of(
                OrgImportSupport.column("empNo", "工号", ImportValueType.CODE, true, null),
                OrgImportSupport.column("qualTypeCode", "资格类型编码", ImportValueType.CODE, true, null),
                OrgImportSupport.column(
                        "locationCodes",
                        "授权范围装置编码",
                        ImportValueType.CODE,
                        false,
                        "LOCATION 类型填写，多个编码用英文分号分隔"),
                OrgImportSupport.column(
                        "specialtyCodes",
                        "授权范围专业编码",
                        ImportValueType.CODE,
                        false,
                        "SPECIALTY 类型填写，多个编码用英文分号分隔"),
                OrgImportSupport.column("validFrom", "生效日期", ImportValueType.DATE, true, null),
                OrgImportSupport.column(
                        "validTo", "失效日期", ImportValueType.DATE, false, "留空时按资格类型默认有效期处理"),
                OrgImportSupport.column("certNo", "授权文件号", ImportValueType.TEXT, false, null),
                OrgImportSupport.column(
                        "attachmentFileName",
                        "授权文件附件",
                        ImportValueType.FILE,
                        false,
                        "填写唯一匹配的上传文件名"));
    }

    @Override
    public List<String> uniqueKey() {
        return List.of("empNo", "qualTypeCode", "validFrom");
    }

    @Override
    public List<String> dependsOn() {
        return List.of("T02_PERSON");
    }

    @Override
    public List<String> requiredPermissions() {
        return PERMISSIONS;
    }

    @Override
    public Map<String, Object> prepareReferences(List<ImportRow> rows, ImportContext context) {
        if (context.confirming()) {
            OrgImportSupport.requireOperator(context, requiredPermissions());
            // Q-668：每批独立提交，开写前须覆盖后续批次的失权。已绑定的附件不作临时文件重验。
            for (var row : rows) {
                var errors = OrgImportSupport.errors();
                validateTargets(row, errors);
                if (!errors.isEmpty()) throw new BizException(CommonErrors.NOT_FOUND);
            }
        }
        return Map.of();
    }

    @Override
    public RowResult validate(ImportRow row, ImportContext context) {
        OrgImportSupport.requireOperator(context, requiredPermissions());
        List<ImportFieldError> errors = OrgImportSupport.errors();
        var type = validateTargets(row, errors);
        String fileName = OrgImportSupport.text(row, "attachmentFileName");
        List<UUID> fileIds = context.fileIds(row);
        if (fileIds.size() > 1) {
            errors.add(new ImportFieldError("attachmentFileName", "每行只能关联一个授权文件附件"));
        }
        if (fileName != null && fileIds.isEmpty()) {
            errors.add(new ImportFieldError("attachmentFileName", "上传文件名未匹配到本行附件"));
        }
        if (fileName == null && !fileIds.isEmpty()) {
            errors.add(new ImportFieldError("attachmentFileName", "已关联附件时必须填写文件名"));
        }
        if (type != null && type.requiresAttachment() && fileIds.isEmpty()) {
            errors.add(new ImportFieldError("attachmentFileName", "该资格类型必须提供实际授权文件附件"));
        }
        if (!fileIds.isEmpty()) {
            OrgQualificationAttachmentPort attachmentPort = attachmentProvider.getIfAvailable();
            if (attachmentPort == null) {
                errors.add(new ImportFieldError("attachmentFileName", "附件校验服务暂不可用"));
            } else if (!attachmentPort.allTemporaryFilesOwnedByCurrentUser(fileIds)) {
                errors.add(new ImportFieldError("attachmentFileName", "附件不存在、非当前用户上传或已不处于临时状态"));
            }
        }
        return OrgImportSupport.result(errors);
    }

    private OrgQualificationService.QualificationTypeView validateTargets(
            ImportRow row, List<ImportFieldError> errors) {
        String empNo = OrgImportSupport.requiredText(row, "empNo", "工号", errors);
        String typeCode = OrgImportSupport.requiredText(row, "qualTypeCode", "资格类型编码", errors);
        List<String> locationCodes = OrgImportSupport.codes(row, "locationCodes", errors);
        List<String> specialtyCodes = OrgImportSupport.codes(row, "specialtyCodes", errors);
        LocalDate validFrom = OrgImportSupport.date(row, "validFrom", "生效日期", true, errors);
        LocalDate validTo = OrgImportSupport.date(row, "validTo", "失效日期", false, errors);
        if (validFrom != null && validTo != null && validTo.isBefore(validFrom)) {
            errors.add(new ImportFieldError("validTo", "失效日期不能早于生效日期"));
        }
        OrgPersonService.PersonView person = null;
        if (empNo != null) {
            person = personService.findByEmployeeNo(empNo, null).orElse(null);
            if (person == null) {
                errors.add(new ImportFieldError("empNo", "人员工号不存在或不在当前数据范围内"));
            } else if (!"ACTIVE".equals(person.status())) {
                errors.add(new ImportFieldError("empNo", "离职人员不能新增资格授权"));
            }
        }
        OrgQualificationService.QualificationTypeView type =
                typeCode == null
                        ? null
                        : qualificationService.types(false).stream()
                                .filter(candidate -> candidate.code().equals(typeCode))
                                .findFirst()
                                .orElse(null);
        if (typeCode != null && type == null) {
            errors.add(new ImportFieldError("qualTypeCode", "资格类型编码不存在或已停用"));
        }
        if (type != null) {
            validateScope(type.scopeKind(), locationCodes, specialtyCodes, errors);
        }
        if (person != null && type != null && validFrom != null) {
            var target =
                    qualificationService.importMatches(person.id(), type.code(), validFrom, null);
            if (target.isEmpty()) {
                errors.add(new ImportFieldError("empNo", "人员工号不存在或不在当前数据范围内"));
            } else if (target.get().size() > 1) {
                errors.add(new ImportFieldError("validFrom", "同一人员、资格类型和生效日期存在重复授权"));
            } else if (!target.get().isEmpty()
                    && "REVOKED".equals(target.get().getFirst().status())) {
                errors.add(new ImportFieldError("validFrom", "已撤销授权不能通过导入恢复"));
            }
        }
        return type;
    }

    @Override
    public UpsertResult upsert(ImportRow row, ImportContext context) {
        OrgImportSupport.requireOperator(context, requiredPermissions());
        OrgImportSupport.requireValid(validate(row, context));
        String empNo = OrgImportSupport.text(row, "empNo");
        String typeCode = OrgImportSupport.text(row, "qualTypeCode");
        List<String> locationCodes =
                OrgImportSupport.codes(row, "locationCodes", OrgImportSupport.errors());
        List<String> specialtyCodes =
                OrgImportSupport.codes(row, "specialtyCodes", OrgImportSupport.errors());
        LocalDate validFrom =
                OrgImportSupport.date(row, "validFrom", "生效日期", true, OrgImportSupport.errors());
        LocalDate validTo =
                OrgImportSupport.date(row, "validTo", "失效日期", false, OrgImportSupport.errors());
        List<UUID> fileIds = context.fileIds(row);
        OrgPersonService.PersonView person =
                personService
                        .findByEmployeeNo(empNo, null)
                        .orElseThrow(() -> new IllegalStateException("预校验通过后人员不可用"));
        OrgQualificationService.QualificationTypeView type =
                qualificationService.types(false).stream()
                        .filter(candidate -> candidate.code().equals(typeCode))
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("预校验通过后资格类型不可用"));
        List<UUID> locationIds = resolveLocations(type.scopeKind(), locationCodes);
        String certNo = OrgImportSupport.text(row, "certNo");
        List<OrgQualificationService.QualificationImportState> matches =
                qualificationService
                        .importMatches(person.id(), typeCode, validFrom, null)
                        .orElseThrow(() -> new BizException(CommonErrors.NOT_FOUND));
        OrgQualificationService.QualificationCommand command =
                new OrgQualificationService.QualificationCommand(
                        person.id(),
                        typeCode,
                        locationIds,
                        specialtyCodes,
                        certNo,
                        null,
                        validFrom,
                        validTo,
                        fileIds);
        if (matches.isEmpty()) {
            OrgQualificationService.QualificationView created =
                    qualificationService.grant(command, null);
            return new UpsertResult(
                    created.id(), true, Map.of("qualificationId", created.id().toString()));
        }
        if (matches.size() != 1 || "REVOKED".equals(matches.getFirst().status())) {
            throw new IllegalStateException("预校验通过后授权匹配对象发生变化");
        }
        OrgQualificationService.QualificationImportState existing = matches.getFirst();
        OrgQualificationService.QualificationUpdateCommand updateCommand =
                new OrgQualificationService.QualificationUpdateCommand(
                        existing.version(),
                        person.id(),
                        typeCode,
                        locationIds,
                        specialtyCodes,
                        certNo,
                        null,
                        validFrom,
                        validTo,
                        fileIds);
        OrgQualificationService.QualificationView updated =
                qualificationService.updateQualificationFromImport(
                        existing.id(), updateCommand, null);
        return new UpsertResult(
                updated.id(), false, Map.of("qualificationId", updated.id().toString()));
    }

    private void validateScope(
            String scopeKind,
            List<String> locationCodes,
            List<String> specialtyCodes,
            List<ImportFieldError> errors) {
        switch (scopeKind) {
            case "NONE" -> {
                if (!locationCodes.isEmpty() || !specialtyCodes.isEmpty()) {
                    errors.add(new ImportFieldError("locationCodes", "NONE 类型不能填写位置或专业范围"));
                    errors.add(new ImportFieldError("specialtyCodes", "NONE 类型不能填写位置或专业范围"));
                }
            }
            case "LOCATION" -> {
                if (locationCodes.isEmpty() || !specialtyCodes.isEmpty()) {
                    errors.add(
                            new ImportFieldError("locationCodes", "LOCATION 类型须填写装置编码且不能填写专业范围"));
                    return;
                }
                OrgQualificationLocationAccess guard = locationAccess.getIfAvailable();
                if (guard == null) {
                    errors.add(new ImportFieldError("locationCodes", "位置编码校验服务暂不可用"));
                    return;
                }
                List<UUID> resolved = guard.resolveReadableActiveCodes(locationCodes);
                if (resolved.size() != locationCodes.size()
                        || resolved.stream().distinct().count() != resolved.size()) {
                    errors.add(new ImportFieldError("locationCodes", "装置编码不存在、停用或无法唯一解析"));
                }
            }
            case "SPECIALTY" -> {
                if (!locationCodes.isEmpty() || specialtyCodes.isEmpty()) {
                    errors.add(
                            new ImportFieldError("specialtyCodes", "SPECIALTY 类型须填写专业编码且不能填写装置范围"));
                }
            }
            default -> errors.add(new ImportFieldError("qualTypeCode", "资格类型范围配置无效"));
        }
    }

    private List<UUID> resolveLocations(String scopeKind, List<String> locationCodes) {
        if (!"LOCATION".equals(scopeKind)) {
            return List.of();
        }
        OrgQualificationLocationAccess guard = locationAccess.getIfAvailable();
        if (guard == null) {
            throw new IllegalStateException("位置编码校验服务暂不可用");
        }
        List<UUID> resolved = guard.resolveReadableActiveCodes(locationCodes);
        if (resolved.size() != locationCodes.size()
                || resolved.stream().distinct().count() != resolved.size()) {
            throw new IllegalStateException("装置编码无法唯一解析");
        }
        return List.copyOf(resolved);
    }
}
