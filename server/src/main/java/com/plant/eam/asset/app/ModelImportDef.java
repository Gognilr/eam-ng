package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.AssetCatalogImportSupport.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.attr.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import com.plant.eam.common.security.NoDataScope;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** 主数据标准 §12 T06；Q-462/463：型号身份固定，通用参数不是一台设备的完整参数。 */
@Component
@NoDataScope(reason = "Q-465/471/486：分类写范围及有效祖先由原守卫锁定。目录键冲突不返回其他子类数据，型号经 ModelApi 与已有维护服务复核")
public class ModelImportDef implements ImportDef {
    private static final String CODE = "T06_MODEL", BINDING = "modelImportCatalog";
    private static final String ID = "modelId",
            MANUFACTURER = "manufacturerName",
            MODEL = "modelNo",
            CLASS = "classCode",
            MANUAL = "manualFileName";
    private final AssetCatalogImportSupport catalog;
    private final JdbcTemplate jdbc;
    private final ModelTemplateReferenceGuard guard;
    private final ClassificationApi classes;
    private final AttrTemplateApi templates;
    private final ClassTemplateReferenceApi published;
    private final ModelTemplateDefaultsApi defaults;
    private final ModelApi models;
    private final ModelCreationService creation;
    private final ModelMaintenanceService maintenance;
    private final Ids ids;

    ModelImportDef(
            AssetCatalogImportSupport catalog,
            JdbcTemplate jdbc,
            ModelTemplateReferenceGuard guard,
            ClassificationApi classes,
            AttrTemplateApi templates,
            ClassTemplateReferenceApi published,
            ModelTemplateDefaultsApi defaults,
            ModelApi models,
            ModelCreationService creation,
            ModelMaintenanceService maintenance,
            Ids ids) {
        this.catalog = catalog;
        this.jdbc = jdbc;
        this.guard = guard;
        this.classes = classes;
        this.templates = templates;
        this.published = published;
        this.defaults = defaults;
        this.models = models;
        this.creation = creation;
        this.maintenance = maintenance;
        this.ids = ids;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String name() {
        return "型号";
    }

    @Override
    public List<ImportParam> params() {
        return List.of(
                new ImportParam(
                        "classId",
                        "设备子类 ID",
                        ImportValueType.UUID,
                        true,
                        null,
                        "选择有维护权限的设备子类，按该子类当前发布版本生成通用参数列"));
    }

    @Override
    public List<String> uniqueKey() {
        return List.of(MANUFACTURER, MODEL);
    }

    @Override
    public List<String> dependsOn() {
        return List.of(ManufacturerImportDef.CODE);
    }

    @Override
    public List<String> requiredPermissions() {
        return List.of(EDIT, "asset:class:view");
    }

    @Override
    @Transactional
    public List<ImportColumn> columns(Map<String, Object> params) {
        var binding = binding(actor(), params);
        var result = new ArrayList<ImportColumn>();
        result.add(
                column(MANUFACTURER, "制造商", ImportValueType.TEXT, true, "填写已有启用制造商的完整名称，不按简称匹配"));
        result.add(column(MODEL, "型号", ImportValueType.TEXT, true, "按文本填写，制造商和型号不可更改"));
        result.add(
                column(
                        CLASS,
                        "子类编码",
                        ImportValueType.CODE,
                        true,
                        "本表仅适用：" + binding.leaf().code()));
        result.add(column(ID, "原型号 ID", ImportValueType.UUID, false, "修改时填写结果中的型号 ID"));
        result.add(versionColumn());
        // 尚无说明书专属上传类别与重复绑定规则。保留文件名并在原行阻断，不借用其他文件分类。
        result.add(column(MANUAL, "说明书附件名", ImportValueType.TEXT, false, "当前未开放说明书绑定，填写文件名将阻断该行"));
        result.add(column(binding.marker(), "模板标记", ImportValueType.TEXT, false, "保留列标题，内容留空"));
        if (binding.template() != null)
            result.addAll(EquipmentImportTemplate.columns(binding.template(), false));
        return List.copyOf(result);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<String, Object> prepareReferences(List<ImportRow> rows, ImportContext ctx) {
        return Map.of(BINDING, binding(ctx.operatorId(), ctx.params()));
    }

    private Binding binding(UUID actor, Map<String, Object> params) {
        catalog.authorize(actor, requiredPermissions());
        if (!(params.get("classId") instanceof String raw))
            throw new BizException(CommonErrors.BAD_REQUEST);
        UUID id;
        try {
            id = UUID.fromString(raw);
            if (!id.toString().equalsIgnoreCase(raw)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            throw new BizException(CommonErrors.BAD_REQUEST);
        }
        guard.lockWritableTarget(id);
        var leaf = classes.get(id);
        if (leaf == null || !id.equals(leaf.id()) || !leaf.enabled()) throw denied();
        var current = templates.templateFor("EQUIP_CLASS", id.toString());
        if (current.isEmpty() && templates.hasApplicableBinding("EQUIP_CLASS", id.toString()))
            throw conflict();
        TemplateVersionRef template =
                current.isEmpty() ? null : published.requireCurrent(id, current.get().versionId());
        if (current.isPresent()
                && (template == null
                        || !current.get().versionId().equals(template.versionId())
                        || !current.get().templateId().equals(template.templateId())
                        || !"EQUIP_CLASS".equals(template.targetKind())
                        || (template.targetRef() != null
                                && !id.toString().equals(template.targetRef()))
                        || !current.get().definition().equals(template.definition())))
            throw conflict();
        catalog.authorize(actor, requiredPermissions());
        String marker =
                "template_"
                        + ImportFingerprint.of(
                                CODE,
                                "v1",
                                id.toString(),
                                leaf.code(),
                                Integer.toString(leaf.version()),
                                template == null ? null : template.versionId().toString());
        return new Binding(leaf, template, marker);
    }

    @Override
    public List<String> duplicateKeys(ImportRow row, ImportContext ctx) {
        var name = text(row, MANUFACTURER);
        var number = text(row, MODEL);
        return name == null || number == null
                ? List.of()
                : List.of(ImportFingerprint.of(CODE, name, number));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public RowResult validate(ImportRow row, ImportContext ctx) {
        return plan(row, ctx, true).result();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UpsertResult upsert(ImportRow row, ImportContext ctx) {
        requireConfirmation(ctx);
        // 导入中心已在同一批事务锁定并比较预检摘要。保存仍经过原服务的授权、模板校验和审计。
        var p = plan(row, ctx, false);
        if (!p.result().valid()) throw conflict();
        ModelView saved =
                switch (p.result().action()) {
                    case CREATED ->
                            creation.create(
                                    new ModelCreateRequest(
                                            p.maker().id(),
                                            p.number(),
                                            p.classId(),
                                            p.attrs(),
                                            p.attrVersion(),
                                            null));
                    case UPDATED -> {
                        var request = new ModelUpdateRequest();
                        request.setVersion(p.before().version());
                        request.setCommonAttrs(p.attrs());
                        request.setAttrVersionId(p.attrVersion());
                        yield maintenance.update(p.before().id(), request);
                    }
                    case REPLAYED -> p.before();
                    default -> throw denied();
                };
        catalog.authorize(ctx.operatorId(), requiredPermissions());
        if (!p.classId().equals(saved.classId())
                || !p.maker().id().equals(saved.manufacturerId())
                || !p.number().equals(saved.modelNo())
                || !saved.enabled()
                || (p.before() != null && !p.before().id().equals(saved.id()))) throw conflict();
        return new UpsertResult(
                saved.id(),
                p.before() == null,
                Map.of(
                        ID,
                        saved.id().toString(),
                        VERSION,
                        saved.version(),
                        "manufacturerId",
                        p.maker().id().toString(),
                        "classId",
                        p.classId().toString()),
                REPLAYED.equals(p.result().action()));
    }

    private Plan plan(ImportRow row, ImportContext ctx, boolean validateValues) {
        catalog.authorize(ctx.operatorId(), requiredPermissions());
        if (!(ctx.references().get(BINDING) instanceof Binding binding)
                || !binding.leaf()
                        .id()
                        .toString()
                        .equalsIgnoreCase(Objects.toString(ctx.params().get("classId"), "")))
            throw denied();
        var leaf = binding.leaf();
        var template = binding.template();
        var errors = new ArrayList<ImportFieldError>();
        if (!row.values().containsKey(binding.marker()) || text(row, binding.marker()) != null)
            errors.add(new ImportFieldError(CLASS, "子类或发布版本已变化，请重新下载模板"));
        if (!leaf.code().equals(text(row, CLASS)))
            errors.add(new ImportFieldError(CLASS, "子类编码与所选模板不一致"));
        if (text(row, MANUAL) != null || !ctx.fileIds(row).isEmpty())
            errors.add(new ImportFieldError(MANUAL, "说明书尚未开放绑定，本行不会写入；请核对附件处理方式"));
        var name = key(row, MANUFACTURER, MAKER_LIMIT, errors);
        var number = key(row, MODEL, MODEL_LIMIT, errors);
        if (!errors.isEmpty()) return Plan.rejected(errors);
        var maker = catalog.manufacturer(name, ctx);
        if (maker == null || !maker.enabled()) {
            errors.add(new ImportFieldError(MANUFACTURER, "制造商不存在或已停用，请先核对 T05"));
            return Plan.rejected(errors);
        }
        var old = resolve(maker.id(), number, leaf.id(), ctx.confirming(), errors);
        if (!errors.isEmpty()) return Plan.rejected(errors);
        var previous = old == null ? null : old.commonAttrs();
        ObjectNode attrs =
                previous == null
                        ? JsonNodeFactory.instance.objectNode()
                        : (ObjectNode) previous.deepCopy();
        boolean supplied =
                template != null && EquipmentImportTemplate.apply(template, row, attrs, errors);
        boolean changed = old != null && supplied && !attrs.equals(previous);
        var action =
                action(
                        row,
                        ID,
                        old == null ? null : old.id(),
                        old == null ? 0 : old.version(),
                        changed,
                        errors);
        UUID version = supplied ? template.versionId() : null;
        if (supplied
                && old != null
                && (!Objects.equals(version, old.attrVersionId())
                        && (old.attrVersionId() != null
                                || (previous != null && !previous.isEmpty()))))
            errors.add(new ImportFieldError(CLASS, "型号原参数版本与当前模板不一致，请先核对迁移，不自动覆盖"));
        if (!errors.isEmpty()) return Plan.rejected(errors);
        if (validateValues && supplied) {
            // 校验已填的默认值；不把设备必填规则套给型号，不凭单元格自报存在的对象引用。
            var receipt =
                    defaults.validateForModel(
                            old == null ? ids.newId() : old.id(),
                            leaf.id(),
                            version,
                            attrs,
                            old == null);
            if (receipt == null || receipt.validation() == null) throw denied();
            for (var issue : receipt.validation().errors())
                errors.add(new ImportFieldError("attr." + issue.fieldPath(), issue.message()));
            if (!errors.isEmpty()) return Plan.rejected(errors);
            if (!receipt.validation().valid()
                    || !version.equals(receipt.templateVersionId())
                    || !attrs.equals(receipt.values())) throw denied();
        }
        catalog.authorize(ctx.operatorId(), requiredPermissions());
        var hash =
                ImportFingerprint.of(
                        CODE,
                        binding.marker(),
                        maker.id().toString(),
                        Integer.toString(maker.version()),
                        number,
                        old == null ? null : old.id().toString(),
                        old == null ? null : Integer.toString(old.version()),
                        old == null ? null : Objects.toString(old.attrVersionId(), null),
                        attrs.toString());
        return new Plan(
                new RowResult(List.of(), action, hash),
                maker,
                number,
                leaf.id(),
                old,
                attrs,
                version);
    }

    private ModelView resolve(
            UUID maker, String number, UUID classId, boolean lock, List<ImportFieldError> errors) {
        // 名称键在全厂唯一。冲突时不读取、不锁定或回传其他子类的 ID、名称、参数。
        var matches =
                jdbc.query(
                        "select case when class_id=? then id end from asset.model where manufacturer_id=? and model_no=?",
                        (rs, n) -> rs.getObject(1, UUID.class),
                        classId,
                        maker,
                        number);
        if (matches.isEmpty()) return null;
        if (matches.size() != 1 || matches.getFirst() == null) {
            errors.add(new ImportFieldError(MODEL, "型号键不可用，请核对制造商、子类和型号"));
            return null;
        }
        UUID id = matches.getFirst();
        if (lock
                && jdbc.queryForList(
                                        "select id from asset.model where class_id=? and manufacturer_id=? and model_no=? and id=? for update",
                                        UUID.class,
                                        classId,
                                        maker,
                                        number,
                                        id)
                                .size()
                        != 1) throw conflict();
        var current = models.get(id);
        if (!id.equals(current.id())
                || !maker.equals(current.manufacturerId())
                || !number.equals(current.modelNo())
                || !classId.equals(current.classId())) throw denied();
        if (!current.enabled()) errors.add(new ImportFieldError(MODEL, "型号已停用，请先核对目录"));
        return current;
    }

    private record Binding(ClassificationRef leaf, TemplateVersionRef template, String marker) {}

    private record Plan(
            RowResult result,
            ManufacturerView maker,
            String number,
            UUID classId,
            ModelView before,
            ObjectNode attrs,
            UUID attrVersion) {
        static Plan rejected(List<ImportFieldError> errors) {
            return new Plan(new RowResult(errors), null, null, null, null, null, null);
        }
    }
}
