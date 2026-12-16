package com.plant.eam.asset.imports;

import static com.plant.eam.common.imports.ImportValueType.*;

import com.plant.eam.asset.api.LocationCreateRequest;
import com.plant.eam.asset.api.LocationRef;
import com.plant.eam.asset.app.LocationCommandFacade;
import com.plant.eam.asset.domain.LocationNodeType;
import com.plant.eam.asset.domain.LocationTagPolicy;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import java.util.*;
import org.springframework.stereotype.Component;

/** T04：位号或同级名称为业务键。内码只作稳定交叉核对和层级定位，不能借此改位号。 */
@Component
public class LocationImportDef extends LocationImportSheet {
    // Q-429：物化路径为 /uuid/…，每层增加 UUID 36 字符和一个斜线。
    private static final int MAX_DEPTH = (1000 - 1) / 37;
    private static final int NAME_CAPACITY = 100; // asset.location.name 的物理列长度。
    private static final String INDEX = "t04OrderedParents";

    public LocationImportDef(LocationImportAccess access, LocationCommandFacade commands) {
        super(access, commands);
    }

    @Override
    public String code() {
        return "T04_LOCATION";
    }

    @Override
    public String name() {
        return "位置树";
    }

    @Override
    public List<String> dependsOn() {
        return List.of("T01_ORG");
    }

    @Override
    public List<String> uniqueKey() {
        return List.of("tagNo", "parentCode", "name");
    }

    @Override
    public List<ImportColumn> columns(Map<String, Object> params) {
        return List.of(
                column("locationCode", "位置内码", CODE, true, "创建须明确提供，最多20字符；创建后不可修改"),
                column("nodeType", "节点类型", CODE, true, "SITE、UNIT、AREA、TAG、SUB_TAG"),
                column("parentCode", "上级位置内码", CODE, false, "根节点留空；上级须已存在或在本文件前面列出，不允许移动"),
                column("name", "节点名称", TEXT, true, "无位号时按同级名称识别"),
                column("tagNo", "位号", CODE, false, "位号及附属位号必填，限大写字母、数字和短横线"),
                column("tagSource", "位号来源", CODE, true, "DESIGN 或 SUPPLEMENT，补编必须有依据"),
                column("supplementBasis", "补编依据", TEXT, false, "最多300字符"),
                column("relationType", "机组关系", CODE, false, "新建附属位号必填：驱动机、辅机、附属；关系变更使用 T08"),
                column("mainItemNo", "主项号", CODE, false, "留空保留原值"),
                column("ownerName", "属地单位名称", TEXT, false, "新增时精确匹配唯一启用组织，空则继承。已存在节点请用属地变更动作调整"),
                column("description", "描述", TEXT, false, "留空保留原值"),
                column("inspectionPoint", "是否巡检点", BOOLEAN, true, "true 或 false"),
                column("sort", "排序", INTEGER, true, "位置排序整数"),
                column("version", "位置版本", INTEGER, false, "修改已有位置必填"),
                column("template_t04_v1", "模板版本", TEXT, false, "请使用系统下载的当前模板"));
    }

    private record Parents(Map<String, ImportRow> rows, Set<String> duplicates) {}

    @Override
    public Map<String, Object> prepareReferences(List<ImportRow> rows, ImportContext context) {
        Map<String, ImportRow> index = new HashMap<>();
        Set<String> duplicates = new HashSet<>();
        for (var row : rows) {
            var code = text(row, "locationCode");
            if (code != null && index.putIfAbsent(code, row) != null) duplicates.add(code);
        }
        return Map.of(INDEX, new Parents(Map.copyOf(index), Set.copyOf(duplicates)));
    }

    @Override
    public List<String> duplicateKeys(ImportRow row, ImportContext context) {
        List<String> keys = new ArrayList<>();
        var code = text(row, "locationCode");
        var tag = text(row, "tagNo");
        var name = text(row, "name");
        if (code != null) keys.add(ImportFingerprint.of("code", code));
        if (tag != null) keys.add(ImportFingerprint.of("tag", tag));
        else if (name != null)
            keys.add(ImportFingerprint.of("node", text(row, "parentCode"), name));
        return List.copyOf(keys);
    }

    @Override
    Plan resolve(ImportRow row, ImportContext context) {
        return resolve(row, context, 1);
    }

    private Plan resolve(ImportRow row, ImportContext context, int level) {
        if (level > MAX_DEPTH) throw invalid("parentCode", "位置层级超出路径长度");
        String code = code(row, "locationCode", 20, true);
        var type = type(row);
        String parentCode = code(row, "parentCode", 20, false);
        if (code.equals(parentCode)) throw invalid("parentCode", "上级不能是当前位置");
        String name = text(row, "name");
        if (name == null || name.length() > NAME_CAPACITY) throw invalid("name", "节点名称必填，最多100字符");
        String tag = code(row, "tagNo", 50, false);
        String source = code(row, "tagSource", 12, true);
        String basis = optional(row, "supplementBasis", 300, null);
        try {
            LocationTagPolicy.validate(type, tag, source, basis);
        } catch (BizException invalidTag) {
            if (!"DESIGN".equals(source) && !"SUPPLEMENT".equals(source))
                throw invalid("tagSource", "位号来源须为 DESIGN 或 SUPPLEMENT");
            if ("SUPPLEMENT".equals(source) && basis == null)
                throw invalid("supplementBasis", "补编位号须提供依据");
            throw invalid("tagNo", "位号和附属位号必填，仅允许大写字母、数字和短横线");
        }
        var parent = parent(row, context, parentCode, level);
        if (parent.depth() >= MAX_DEPTH) throw invalid("parentCode", "位置路径超长");
        var current = access.byCode(code, "locationCode", context);
        if (current != null) {
            if (basis == null && source.equals(current.tagSource()))
                basis = current.supplementBasis();
            if (parent.planned() || !Objects.equals(current.parentId(), parent.id()))
                throw invalid("parentCode", "导入不能移动位置，请使用位置移动动作");
            if (!current.nodeType().equals(type.name())
                    || !Objects.equals(current.tagNo(), tag)
                    || (tag == null && !current.name().equals(name)))
                throw invalid("locationCode", "位置内码与原节点类型、位号或同级名称不一致");
        }
        String relation = relation(row);
        if (type == LocationNodeType.SUB_TAG) {
            if (!"TAG".equals(parent.type())) throw invalid("parentCode", "附属位号必须挂在主位号下");
            if (current != null && relation == null) relation = current.relationType();
            if (relation == null) throw invalid("relationType", "新建附属位号须明确关系类型");
            if (current != null && !relation.equals(current.relationType()))
                throw invalid("relationType", "调整机组关系请使用 T08");
        } else if (relation != null) throw invalid("relationType", "仅附属位号可指定关系类型");

        var ownerName = text(row, "ownerName");
        var matched = ownerName == null ? null : access.owner(ownerName, context);
        if (current != null && matched != null && !matched.id().equals(current.ownerOrgId()))
            throw invalid("ownerName", "导入不能变更属地，请使用设置属地动作");
        UUID owner = matched != null ? matched.id() : current == null ? null : current.ownerOrgId();
        UUID effective = owner != null ? owner : parent.effectiveOwner();
        if (current != null && !Objects.equals(effective, current.effectiveOwnerOrgId()))
            throw invalid("parentCode", "属地继承信息不一致，请核对位置树");
        UUID id = current == null ? null : current.id();
        access.requireScope(id, effective, "ownerName", context);
        access.requireIdentity(id, parent.id(), parent.planned(), tag, name);

        String mainItem = code(row, "mainItemNo", 20, false);
        if (mainItem == null && current != null) mainItem = current.mainItemNo();
        var description =
                optional(row, "description", 300, current == null ? null : current.description());
        String inspection = text(row, "inspectionPoint");
        if (!"true".equalsIgnoreCase(inspection) && !"false".equalsIgnoreCase(inspection))
            throw invalid("inspectionPoint", "请填写 true 或 false");
        var desired =
                new LocationCreateRequest(
                        code,
                        type.name(),
                        parent.id(),
                        owner,
                        name,
                        tag,
                        mainItem,
                        relation,
                        current == null ? null : current.positionGroupId(),
                        Boolean.valueOf(inspection),
                        source,
                        basis,
                        description,
                        integer(row, "sort", true));
        String ownerProof =
                matched == null
                        ? null
                        : ImportFingerprint.of(
                                matched.id().toString(),
                                Long.toString(matched.version()),
                                ownerName);
        return plan(
                row, current, desired, effective, parent.depth() + 1, parent.proof(), ownerProof);
    }

    private record Parent(
            UUID id,
            String code,
            String type,
            UUID effectiveOwner,
            int depth,
            int version,
            boolean sameSheet) {
        boolean planned() {
            return id == null && code != null;
        }

        String proof() {
            // 同表父行可能刚被分配 UUID。它已按行序校验并写入，以不可复用内码与写后版本复核。
            return ImportFingerprint.of(
                    code,
                    sameSheet ? null : Objects.toString(id, null),
                    type,
                    Objects.toString(effectiveOwner, null),
                    Integer.toString(depth),
                    Integer.toString(version));
        }
    }

    private Parent parent(ImportRow row, ImportContext context, String parentCode, int level) {
        if (parentCode == null) return new Parent(null, null, null, null, 0, 0, false);
        Parents index = (Parents) context.references().get(INDEX);
        ImportRow prior = index == null ? null : index.rows().get(parentCode);
        if (prior != null) {
            if (index.duplicates().contains(parentCode)
                    || prior.sheetIndex() > row.sheetIndex()
                    || (prior.sheetIndex() == row.sheetIndex()
                            && prior.rowNumber() >= row.rowNumber()))
                throw invalid("parentCode", "上级必须唯一且排在子节点之前");
            if (!context.confirming()) {
                Plan predicted;
                try {
                    predicted = resolve(prior, context, level + 1);
                } catch (InvalidRow failure) {
                    throw invalid("parentCode", "请先修正上级节点所在行");
                }
                var old = predicted.current();
                int version =
                        old == null
                                ? 0
                                : old.version() + ("UPDATED".equals(predicted.action()) ? 1 : 0);
                return new Parent(
                        old == null ? null : old.id(),
                        parentCode,
                        predicted.desired().nodeType(),
                        predicted.effectiveOwner(),
                        predicted.depth(),
                        version,
                        true);
            }
        }
        LocationRef stored = access.byCode(parentCode, "parentCode", context);
        if (stored == null) throw unavailable("parentCode");
        return new Parent(
                stored.id(),
                stored.code(),
                stored.nodeType(),
                stored.effectiveOwnerOrgId(),
                stored.depth(),
                stored.version(),
                prior != null);
    }

    private LocationNodeType type(ImportRow row) {
        try {
            return LocationNodeType.valueOf(code(row, "nodeType", 10, true));
        } catch (IllegalArgumentException unknown) {
            throw invalid("nodeType", "请使用 SITE、UNIT、AREA、TAG 或 SUB_TAG");
        }
    }

    private String optional(ImportRow row, String key, int max, String fallback) {
        var value = text(row, key);
        if (value == null) return fallback;
        if (value.length() > max) throw invalid(key, "内容超过列长度");
        return value;
    }
}
