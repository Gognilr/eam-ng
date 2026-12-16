package com.plant.eam.asset.app;

import com.plant.eam.asset.api.ManufacturerView;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Q-452：共享厂商只用精确名称查找，不按简称、模糊名称或相似拼写自动合并。 */
@Component
@NoDataScope(reason = "只查全厂共享厂商键；真实权限和身份复核后经原目录服务读取，型号范围由 T06 单独校验")
class AssetCatalogImportSupport {
    static final String EDIT = "asset:model:edit";
    static final String VERSION = "version";
    static final String CREATED = "CREATED", UPDATED = "UPDATED", REPLAYED = "REPLAYED";
    // hardcode-ok: B01 asset.manufacturer.name 和 asset.model.model_no 列容量。
    static final int MAKER_LIMIT = 200, MODEL_LIMIT = 100;

    private final PermissionApi permissions;
    private final JdbcTemplate jdbc;
    private final ManufacturerMaintenanceService makers;

    AssetCatalogImportSupport(
            PermissionApi permissions, JdbcTemplate jdbc, ManufacturerMaintenanceService makers) {
        this.permissions = permissions;
        this.jdbc = jdbc;
        this.makers = makers;
    }

    static UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p.userId();
    }

    void authorize(UUID expected, List<String> required) {
        if (!actor().equals(expected)
                || !required.stream().allMatch(p -> permissions.has(expected, p))
                || !actor().equals(expected)) throw denied();
    }

    static void requireConfirmation(ImportContext ctx) {
        if (!ctx.confirming()
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
    }

    ManufacturerView manufacturer(String name, ImportContext ctx) {
        authorize(ctx.operatorId(), List.of(EDIT));
        List<UUID> matches =
                ctx.confirming()
                        ? jdbc.queryForList(
                                "select id from asset.manufacturer where name=? for update",
                                UUID.class,
                                name)
                        : jdbc.queryForList(
                                "select id from asset.manufacturer where name=?", UUID.class, name);
        if (matches.size() > 1) throw conflict();
        if (matches.isEmpty()) return null;
        var found = makers.get(matches.getFirst());
        authorize(ctx.operatorId(), List.of(EDIT));
        if (!matches.getFirst().equals(found.id()) || !name.equals(found.name())) throw conflict();
        return found;
    }

    static ImportColumn column(
            String key, String name, ImportValueType type, boolean required, String help) {
        return new ImportColumn(key, name, type, required, null, null, help);
    }

    static ImportColumn versionColumn() {
        return column(
                VERSION,
                "原版本",
                ImportValueType.INTEGER,
                false,
                "仅变更已有资料时填写，须与原 ID 一起取自最新记录；留空不能覆盖已有资料");
    }

    static String text(ImportRow row, String key) {
        Object value = row.values().get(key);
        return value == null || value.toString().isBlank() ? null : value.toString();
    }

    static String key(ImportRow row, String column, int limit, List<ImportFieldError> errors) {
        var value = text(row, column);
        if (value == null
                || value.length() > limit
                || !value.equals(value.strip())
                || !(row.values().get(column) instanceof String)) {
            errors.add(new ImportFieldError(column, "请填写无首尾空格的标识文本，最长 " + limit + " 个字符"));
            return null;
        }
        return value;
    }

    /** 自然键用于定位；改写另须校对结果中的不可变 ID 和行版本，不能借回收名称覆盖新对象。 */
    static String action(
            ImportRow row,
            String identity,
            UUID existing,
            int current,
            boolean changed,
            List<ImportFieldError> errors) {
        String supplied = text(row, identity), version = text(row, VERSION);
        if (existing == null) {
            if (supplied != null || version != null)
                errors.add(new ImportFieldError(identity, "原记录已不匹配，不能按新建处理"));
            return CREATED;
        }
        if (changed || supplied != null || version != null) {
            if (!existing.toString().equalsIgnoreCase(supplied))
                errors.add(new ImportFieldError(identity, "请核对原 ID，禁止按名称或编号直接覆盖"));
            if (!Integer.toString(current).equals(version))
                errors.add(new ImportFieldError(VERSION, "请填写与原记录一致的最新版本"));
        }
        return changed ? UPDATED : REPLAYED;
    }

    static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }
}
