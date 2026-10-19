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
import com.plant.eam.org.app.OrgUnitCommandService;
import com.plant.eam.org.app.OrgUnitView;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** T01 organization import. Relationship columns use stable organization and catalog codes. */
@Component
public class OrgUnitImportDef implements ImportDef {

    private static final List<String> PERMISSIONS = List.of("sys:org:edit");
    private final OrgUnitCommandService unitService;
    private final OrgCatalogService catalogService;

    public OrgUnitImportDef(OrgUnitCommandService unitService, OrgCatalogService catalogService) {
        this.unitService = unitService;
        this.catalogService = catalogService;
    }

    @Override
    public String code() {
        return "T01_ORG";
    }

    @Override
    public String name() {
        return "组织";
    }

    @Override
    public List<ImportParam> params() {
        return List.of();
    }

    @Override
    public List<ImportColumn> columns(Map<String, Object> params) {
        return List.of(
                OrgImportSupport.column("orgName", "组织名称", ImportValueType.TEXT, true, null),
                OrgImportSupport.column(
                        "parentOrgCode", "上级组织编码", ImportValueType.CODE, false, "根组织留空"),
                OrgImportSupport.column("orgTypeCode", "组织类型编码", ImportValueType.CODE, true, null),
                OrgImportSupport.column(
                        "tagCodes", "属性标签编码", ImportValueType.CODE, false, "多个编码用英文分号分隔"),
                OrgImportSupport.column("sort", "排序", ImportValueType.INTEGER, false, null));
    }

    @Override
    public List<String> uniqueKey() {
        return List.of("orgName", "parentOrgCode");
    }

    @Override
    public List<String> dependsOn() {
        return List.of();
    }

    @Override
    public List<String> requiredPermissions() {
        return PERMISSIONS;
    }

    @Override
    public RowResult validate(ImportRow row, ImportContext context) {
        OrgImportSupport.requireOperator(context, requiredPermissions());
        List<ImportFieldError> errors = OrgImportSupport.errors();
        String name = OrgImportSupport.requiredText(row, "orgName", "组织名称", errors);
        String parentCode = OrgImportSupport.text(row, "parentOrgCode");
        String typeCode = OrgImportSupport.requiredText(row, "orgTypeCode", "组织类型编码", errors);
        List<String> tagCodes = OrgImportSupport.codes(row, "tagCodes", errors);
        OrgImportSupport.integer(row, "sort", "排序", errors);

        List<OrgUnitView> units = unitService.list(false);
        if (parentCode != null
                && units.stream().noneMatch(unit -> unit.code().equals(parentCode))) {
            errors.add(new ImportFieldError("parentOrgCode", "上级组织编码不存在或已停用"));
        }
        if (typeCode != null
                && catalogService.types(false).stream()
                        .noneMatch(type -> type.code().equals(typeCode))) {
            errors.add(new ImportFieldError("orgTypeCode", "组织类型编码不存在或已停用"));
        }
        Set<String> enabledTags =
                catalogService.tags(false).stream()
                        .map(OrgCatalogService.OrgTagView::code)
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
        for (String tagCode : tagCodes) {
            if (!enabledTags.contains(tagCode)) {
                errors.add(new ImportFieldError("tagCodes", "属性标签编码不存在或已停用：" + tagCode));
            }
        }
        return OrgImportSupport.result(errors);
    }

    @Override
    public UpsertResult upsert(ImportRow row, ImportContext context) {
        OrgImportSupport.requireOperator(context, requiredPermissions());
        OrgImportSupport.requireValid(validate(row, context));
        String name = OrgImportSupport.text(row, "orgName");
        String parentCode = OrgImportSupport.text(row, "parentOrgCode");
        String typeCode = OrgImportSupport.text(row, "orgTypeCode");
        List<String> tagCodes = OrgImportSupport.codes(row, "tagCodes", OrgImportSupport.errors());
        Integer sort = OrgImportSupport.integer(row, "sort", "排序", OrgImportSupport.errors());
        List<OrgUnitView> units = unitService.list(false);
        UUID parentId =
                units.stream()
                        .filter(unit -> Objects.equals(unit.code(), parentCode))
                        .map(OrgUnitView::id)
                        .findFirst()
                        .orElse(null);
        OrgUnitView existing =
                units.stream()
                        .filter(unit -> Objects.equals(unit.parentId(), parentId))
                        .filter(unit -> unit.name().equals(name))
                        .findFirst()
                        .orElse(null);
        boolean created = existing == null;
        OrgUnitView saved;
        if (created) {
            saved =
                    unitService.create(
                            new OrgUnitCommandService.CreateUnitCommand(
                                    name, parentId, null, typeCode, null, sort, null, "主数据导入"));
        } else {
            saved =
                    unitService.update(
                            existing.id(),
                            new OrgUnitCommandService.UpdateUnitCommand(
                                    existing.version(),
                                    name,
                                    existing.shortName(),
                                    typeCode,
                                    existing.supervisorPostId(),
                                    sort,
                                    existing.remark(),
                                    "主数据导入"));
        }
        saved =
                unitService.setTags(
                        saved.id(),
                        new OrgUnitCommandService.SetUnitTagsCommand(
                                saved.version(), Set.copyOf(tagCodes), "主数据导入"));
        return new UpsertResult(saved.id(), created, Map.of("orgUnitCode", saved.code()));
    }
}
