package com.plant.eam.asset.imports;

import static com.plant.eam.common.imports.ImportValueType.*;

import com.plant.eam.asset.app.LocationCommandFacade;
import com.plant.eam.asset.domain.LocationNodeType;
import com.plant.eam.asset.domain.LocationTagPolicy;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** T08 是位置关系，不按当前设备定位。不得把普通 TAG 转为 SUB_TAG 或隐式重挂。 */
@Component
public class MachineRelationImportDef extends LocationImportSheet {
    public MachineRelationImportDef(LocationImportAccess access, LocationCommandFacade commands) {
        super(access, commands);
    }

    @Override
    public String code() {
        return "T08_MACHINE_RELATION";
    }

    @Override
    public String name() {
        return "机组关系";
    }

    @Override
    public List<String> dependsOn() {
        return List.of("T04_LOCATION");
    }

    @Override
    public List<String> uniqueKey() {
        return List.of("parentTag", "childTag");
    }

    @Override
    public List<ImportColumn> columns(Map<String, Object> params) {
        return List.of(
                column("parentTag", "父位号", CODE, true, "现有主位号"),
                column("childTag", "子位号", CODE, true, "必须是父位号下已有的附属位号；不会重挂或转换位置类型"),
                column("relationType", "关系类型", CODE, true, "驱动机、辅机、附属，或 DRIVER、AUXILIARY、ATTACHED"),
                column("version", "子位置版本", INTEGER, false, "修改关系时必填，不是设备版本"),
                column("template_t08_v1", "模板版本", TEXT, false, "请使用系统下载的当前模板"));
    }

    @Override
    public List<String> duplicateKeys(ImportRow row, ImportContext context) {
        String child = text(row, "childTag");
        return child == null ? List.of() : List.of(ImportFingerprint.of("child", child));
    }

    @Override
    Plan resolve(ImportRow row, ImportContext context) {
        String parentTag = tag(row, "parentTag");
        String childTag = tag(row, "childTag");
        var relation = relation(row);
        if (relation == null) throw invalid("relationType", "请明确填写关系类型");
        var parent = access.byTag(parentTag, "parentTag", context);
        var child = access.byTag(childTag, "childTag", context);
        if (!"TAG".equals(parent.nodeType())
                || !"SUB_TAG".equals(child.nodeType())
                || !parent.id().equals(child.parentId())
                || parent.id().equals(child.id()))
            throw invalid("childTag", "仅允许维护已有主位号下的附属位号，请先在位置管理中核对节点类型及挂接");
        return plan(
                row,
                child,
                copy(child, relation),
                child.effectiveOwnerOrgId(),
                child.depth(),
                ImportFingerprint.of(
                        parent.id().toString(),
                        parent.code(),
                        parent.tagNo(),
                        Integer.toString(parent.version())),
                null);
    }

    private String tag(ImportRow row, String field) {
        var value = code(row, field, 50, true);
        try {
            LocationTagPolicy.validate(LocationNodeType.TAG, value, "DESIGN", null);
        } catch (BizException invalidTag) {
            throw invalid(field, "位号仅允许大写字母、数字和短横线");
        }
        return value;
    }
}
