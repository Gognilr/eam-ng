package com.plant.eam.asset.imports;

import com.plant.eam.asset.api.LocationCreateRequest;
import com.plant.eam.asset.api.LocationRef;
import com.plant.eam.asset.api.LocationUpdateRequest;
import com.plant.eam.asset.app.LocationCommandFacade;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import java.util.*;

/** Q-433：只走正式创建和原位维护。没有移动、改属地、启停或设备写入口。 */
abstract class LocationImportSheet implements ImportDef {
    static final List<String> PERMISSIONS = List.of("asset:location:view", "asset:location:edit");
    final LocationImportAccess access;
    private final LocationCommandFacade commands;

    LocationImportSheet(LocationImportAccess access, LocationCommandFacade commands) {
        this.access = access;
        this.commands = commands;
    }

    @Override
    public final List<ImportParam> params() {
        return List.of();
    }

    @Override
    public final List<String> requiredPermissions() {
        return PERMISSIONS;
    }

    abstract Plan resolve(ImportRow row, ImportContext context);

    @Override
    public final RowResult validate(ImportRow row, ImportContext context) {
        access.begin(context);
        try {
            var plan = resolve(row, context);
            return new RowResult(List.of(), plan.action(), plan.binding());
        } catch (InvalidRow error) {
            return new RowResult(List.of(error.field));
        }
    }

    @Override
    public final UpsertResult upsert(ImportRow row, ImportContext context) {
        if (!context.confirming()) throw new BizException(CommonErrors.ACCESS_DENIED);
        access.begin(context);
        try {
            var plan = resolve(row, context);
            var saved =
                    switch (plan.action()) {
                        case "CREATED" -> commands.create(plan.desired());
                        case "UPDATED" ->
                                commands.update(
                                        plan.current().id(),
                                        update(plan.desired(), plan.current().version()));
                        case "REPLAYED" -> plan.current();
                        default -> throw new IllegalStateException("位置行没有明确的写入动作");
                    };
            return new UpsertResult(
                    saved.id(),
                    plan.current() == null,
                    Map.of("locationCode", saved.code(), "version", saved.version()),
                    "REPLAYED".equals(plan.action()));
        } catch (InvalidRow conflict) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
    }

    record Plan(
            LocationRef current,
            LocationCreateRequest desired,
            UUID effectiveOwner,
            int depth,
            String action,
            String binding) {}

    static Plan plan(
            ImportRow row,
            LocationRef current,
            LocationCreateRequest desired,
            UUID effectiveOwner,
            int depth,
            String parentProof,
            String ownerProof) {
        var version = integer(row, "version", false);
        if (version != null && (current == null || version != current.version()))
            throw invalid("version", "位置版本已变化或位置不可用，请重新核对");
        String action;
        if (current == null) action = "CREATED";
        else if (update(desired, current.version())
                .equals(update(copy(current, current.relationType()), current.version())))
            action = "REPLAYED";
        else {
            if (version == null) throw invalid("version", "修改已有位置须填写当前版本");
            action = "UPDATED";
        }
        String binding =
                ImportFingerprint.of(
                        action,
                        current == null ? null : current.id().toString(),
                        current == null ? null : Integer.toString(current.version()),
                        parentProof,
                        ownerProof,
                        Objects.toString(effectiveOwner, null),
                        desired.code(),
                        desired.nodeType(),
                        desired.name(),
                        desired.tagNo(),
                        desired.mainItemNo(),
                        desired.relationType(),
                        Objects.toString(desired.positionGroupId(), null),
                        desired.inspectionPoint().toString(),
                        desired.tagSource(),
                        desired.supplementBasis(),
                        desired.description(),
                        desired.sort().toString());
        return new Plan(current, desired, effectiveOwner, depth, action, binding);
    }

    static LocationCreateRequest copy(LocationRef ref, String relation) {
        return new LocationCreateRequest(
                ref.code(),
                ref.nodeType(),
                ref.parentId(),
                ref.ownerOrgId(),
                ref.name(),
                ref.tagNo(),
                ref.mainItemNo(),
                relation,
                ref.positionGroupId(),
                ref.inspectionPoint(),
                ref.tagSource(),
                ref.supplementBasis(),
                ref.description(),
                ref.sort());
    }

    private static LocationUpdateRequest update(LocationCreateRequest req, int version) {
        return new LocationUpdateRequest(
                version,
                req.name(),
                req.tagNo(),
                req.mainItemNo(),
                req.relationType(),
                req.positionGroupId(),
                req.inspectionPoint(),
                req.tagSource(),
                req.supplementBasis(),
                req.description(),
                req.sort());
    }

    static ImportColumn column(
            String key, String name, ImportValueType type, boolean required, String description) {
        return new ImportColumn(key, name, type, required, null, null, description);
    }

    static String text(ImportRow row, String key) {
        var value = row.values().get(key);
        return value == null || value.toString().isBlank() ? null : value.toString().strip();
    }

    static String code(ImportRow row, String key, int length, boolean required) {
        var raw = row.values().get(key);
        if (raw == null || raw.toString().isEmpty()) {
            if (required) throw invalid(key, "缺少必填标识");
            return null;
        }
        var value = raw.toString();
        if (value.length() > length
                || value.codePoints()
                        .anyMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c)))
            throw invalid(key, "标识不可含空格或超长");
        return value;
    }

    static Integer integer(ImportRow row, String field, boolean required) {
        String value = text(row, field);
        if (value == null && !required) return null;
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException error) {
            throw invalid(field, "请填写有效整数");
        }
    }

    static String relation(ImportRow row) {
        var relation = text(row, "relationType");
        return switch (relation) {
            case "DRIVER", "驱动机" -> "DRIVER";
            case "AUXILIARY", "辅机" -> "AUXILIARY";
            case "ATTACHED", "附属" -> "ATTACHED";
            case null -> null;
            default -> throw invalid("relationType", "关系须为驱动机、辅机或附属");
        };
    }

    static InvalidRow unavailable(String field) {
        return invalid(field, "位置标识不可用，请核对编码、位号、上级及权限");
    }

    static InvalidRow invalid(String field, String message) {
        return new InvalidRow(new ImportFieldError(field, message));
    }

    static final class InvalidRow extends RuntimeException {
        private final ImportFieldError field;

        private InvalidRow(ImportFieldError field) {
            super(null, null, false, false);
            this.field = field;
        }
    }
}
