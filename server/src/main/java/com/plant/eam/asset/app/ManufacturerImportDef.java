package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.AssetCatalogImportSupport.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.imports.*;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 主数据标准 §12 T05；复用制造商维护入口，不经导入改名、启停、清空未提供的值或更改备注。 */
@Component
public class ManufacturerImportDef implements ImportDef {
    static final String CODE = "T05_MANUFACTURER";
    private static final String ID = "manufacturerId";
    private static final String MARKER = "template_T05_v1";
    // hardcode-ok: B01 制造商表各文本列容量。
    private static final int SHORT_LIMIT = 50, CONTACT_LIMIT = 300;
    private final AssetCatalogImportSupport catalog;
    private final ManufacturerMaintenanceService makers;

    ManufacturerImportDef(
            AssetCatalogImportSupport catalog, ManufacturerMaintenanceService makers) {
        this.catalog = catalog;
        this.makers = makers;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String name() {
        return "制造商";
    }

    @Override
    public List<ImportParam> params() {
        return List.of();
    }

    @Override
    public List<String> uniqueKey() {
        return List.of("name");
    }

    @Override
    public List<String> dependsOn() {
        return List.of();
    }

    @Override
    public List<String> requiredPermissions() {
        return List.of(EDIT);
    }

    @Override
    public List<ImportColumn> columns(Map<String, Object> params) {
        return List.of(
                column("name", "制造商名称", ImportValueType.TEXT, true, "按文本填写全称，精确匹配；不能通过导入改名"),
                column("shortName", "简称", ImportValueType.TEXT, false, "留空保留原值"),
                column("country", "国别", ImportValueType.TEXT, false, "留空保留原值"),
                column("contact", "联系方式", ImportValueType.TEXT, false, "按文本填写，留空保留原值"),
                column(ID, "原制造商 ID", ImportValueType.UUID, false, "修改时填写结果中的制造商 ID"),
                versionColumn(),
                column(MARKER, "模板标记", ImportValueType.TEXT, false, "保留列标题，内容留空"));
    }

    @Override
    public List<String> duplicateKeys(ImportRow row, ImportContext ctx) {
        var name = text(row, "name");
        return name == null ? List.of() : List.of(ImportFingerprint.of(CODE, name));
    }

    @Override
    public RowResult validate(ImportRow row, ImportContext ctx) {
        return plan(row, ctx).result();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UpsertResult upsert(ImportRow row, ImportContext ctx) {
        requireConfirmation(ctx);
        var p = plan(row, ctx);
        if (!p.result().valid()) throw conflict();
        var before = p.before();
        ManufacturerView after =
                switch (p.result().action()) {
                    case CREATED ->
                            makers.create(
                                    new ManufacturerCreateRequest(
                                            p.name(),
                                            p.shortName(),
                                            p.country(),
                                            p.contact(),
                                            null));
                    case UPDATED ->
                            makers.update(
                                    before.id(),
                                    new ManufacturerUpdateRequest(
                                            before.version(),
                                            before.name(),
                                            p.shortName(),
                                            p.country(),
                                            p.contact(),
                                            before.remark()));
                    case REPLAYED -> before;
                    default -> throw denied();
                };
        var saved = makers.get(after.id());
        catalog.authorize(ctx.operatorId(), requiredPermissions());
        if (!after.equals(saved)
                || !saved.enabled()
                || !p.name().equals(saved.name())
                || !Objects.equals(p.shortName(), saved.shortName())
                || !Objects.equals(p.country(), saved.country())
                || !Objects.equals(p.contact(), saved.contact())
                || !Objects.equals(before == null ? null : before.remark(), saved.remark())
                || (before != null
                        && (!before.id().equals(saved.id())
                                || saved.version()
                                        != before.version()
                                                + (UPDATED.equals(p.result().action()) ? 1 : 0))))
            throw conflict();
        return new UpsertResult(
                saved.id(),
                before == null,
                Map.of(ID, saved.id().toString(), VERSION, saved.version()),
                REPLAYED.equals(p.result().action()));
    }

    private Plan plan(ImportRow row, ImportContext ctx) {
        catalog.authorize(ctx.operatorId(), requiredPermissions());
        var errors = new ArrayList<ImportFieldError>();
        if (!row.values().containsKey(MARKER) || text(row, MARKER) != null)
            errors.add(new ImportFieldError(MARKER, "请使用当前制造商模板并保留空白标记"));
        var name = key(row, "name", MAKER_LIMIT, errors);
        var old = name == null ? null : catalog.manufacturer(name, ctx);
        if (old != null && !old.enabled())
            errors.add(new ImportFieldError("name", "制造商已停用，请先核对目录"));
        var shortName =
                optional(
                        row,
                        "shortName",
                        SHORT_LIMIT,
                        old == null ? null : old.shortName(),
                        errors);
        var country =
                optional(row, "country", SHORT_LIMIT, old == null ? null : old.country(), errors);
        var contact =
                optional(row, "contact", CONTACT_LIMIT, old == null ? null : old.contact(), errors);
        boolean changed =
                old != null
                        && (!Objects.equals(shortName, old.shortName())
                                || !Objects.equals(country, old.country())
                                || !Objects.equals(contact, old.contact()));
        var action =
                action(
                        row,
                        ID,
                        old == null ? null : old.id(),
                        old == null ? 0 : old.version(),
                        changed,
                        errors);
        catalog.authorize(ctx.operatorId(), requiredPermissions());
        var result =
                errors.isEmpty()
                        ? new RowResult(
                                List.of(),
                                action,
                                ImportFingerprint.of(
                                        CODE,
                                        MARKER,
                                        name,
                                        old == null ? null : old.id().toString(),
                                        old == null ? null : Integer.toString(old.version()),
                                        shortName,
                                        country,
                                        contact))
                        : new RowResult(errors);
        return new Plan(result, old, name, shortName, country, contact);
    }

    private static String optional(
            ImportRow row, String column, int limit, String old, List<ImportFieldError> errors) {
        var value = text(row, column);
        if (value == null) return old;
        if (!(row.values().get(column) instanceof String) || value.length() > limit)
            errors.add(new ImportFieldError(column, "请按文本填写，最长 " + limit + " 个字符"));
        return value.strip();
    }

    private record Plan(
            RowResult result,
            ManufacturerView before,
            String name,
            String shortName,
            String country,
            String contact) {}
}
