package com.plant.eam.asset.app;

import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.spi.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
@NoDataScope(reason = "Q-458：资产域为配置目录，仅经既有配置包权限导入导出，不输出分类或业务数据")
public class AssetDomainConfiguration implements ConfigContributor {
    // hardcode-ok: B01资产域表列容量，是接口与DDL技术边界，不是业务策略。
    private static final int MAX_CODE_LENGTH = 32,
            MAX_NAME_LENGTH = 50,
            MAX_DESCRIPTION_LENGTH = 300;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final AuditApi audit;
    private final Ids ids;
    private final Clock clock;

    public AssetDomainConfiguration(
            JdbcTemplate jdbc, PermissionApi permissions, AuditApi audit, Ids ids, Clock clock) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public String section() {
        return "asset-domains";
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConfigItem> export(ExportScope scope) {
        var actor = actor("sys:package:export");
        var rows = values().stream().filter(v -> scope.includes(v.code())).toList();
        same(actor, "sys:package:export");
        return rows;
    }

    @Override
    @Transactional(readOnly = true)
    public ConfigDiffResult diff(List<ConfigItem> incoming) {
        var actor = actor("sys:package:import");
        validate(incoming);
        var existing = new HashMap<String, ConfigItem>();
        values().forEach(v -> existing.put(v.code(), v));
        var result =
                incoming.stream()
                        .map(
                                v ->
                                        new ConfigDiffEntry(
                                                v.code(),
                                                v.name(),
                                                existing.get(v.code()) == null
                                                        ? ConfigChangeType.NEW
                                                        : sameValue(existing.get(v.code()), v)
                                                                ? ConfigChangeType.SAME
                                                                : ConfigChangeType.MODIFIED))
                        .toList();
        same(actor, "sys:package:import");
        return new ConfigDiffResult(section(), result);
    }

    @Override
    @Transactional
    public void apply(List<ConfigItem> items, ConfigApplyMode mode) {
        var actor = actor("sys:package:import");
        validate(items);
        if (mode != ConfigApplyMode.ADD_AND_UPDATE && mode != ConfigApplyMode.ADD_ONLY)
            throw invalid();
        // 固定自然键顺序，避免两个配置包反向锁域导致死锁。
        for (var item : items.stream().sorted(Comparator.comparing(ConfigItem::code)).toList()) {
            same(actor, "sys:package:import");
            var locked =
                    jdbc.query(
                            "select id from asset.asset_domain where code=? for update",
                            (rs, n) -> rs.getObject("id", UUID.class),
                            item.code());
            same(actor, "sys:package:import");
            OffsetDateTime now = OffsetDateTime.now(clock);
            UUID id;
            if (locked.isEmpty()) {
                id = ids.newId();
                jdbc.update(
                        "insert into asset.asset_domain(id,code,name,description,enabled,created_at,created_by) values(?,?,?,?,?,?,?)",
                        id,
                        item.code(),
                        item.name(),
                        item.content().get("description"),
                        item.content().get("enabled"),
                        now,
                        actor.userId());
            } else {
                if (mode == ConfigApplyMode.ADD_ONLY) throw invalid();
                id = locked.getFirst();
                jdbc.update(
                        "update asset.asset_domain set name=?,description=?,enabled=?,updated_at=?,updated_by=?,version=version+1 where id=?",
                        item.name(),
                        item.content().get("description"),
                        item.content().get("enabled"),
                        now,
                        actor.userId(),
                        id);
            }
            if (audit.log(
                            new AuditCommand(
                                    "BUSINESS",
                                    "asset.domain.configure",
                                    "asset",
                                    "ASSET_DOMAIN",
                                    id,
                                    actor.userId(),
                                    actor.getUsername(),
                                    "应用资产域配置",
                                    item))
                    == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
            same(actor, "sys:package:import");
        }
    }

    void initialize(List<ConfigItem> items) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new BizException(CommonErrors.ACCESS_DENIED);
        validate(items);
        for (var item : items)
            jdbc.update(
                    "insert into asset.asset_domain(id,code,name,description,enabled,created_at) values(?,?,?,?,?,?) on conflict(code) do nothing",
                    ids.newId(),
                    item.code(),
                    item.name(),
                    item.content().get("description"),
                    item.content().get("enabled"),
                    OffsetDateTime.now(clock));
    }

    void requireEnabled(String code) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new BizException(CommonErrors.ACCESS_DENIED);
        var rows =
                jdbc.query(
                        "select enabled from asset.asset_domain where code=? for share",
                        (rs, n) -> rs.getBoolean("enabled"),
                        code);
        if (rows.isEmpty() || !rows.getFirst())
            throw new BizException(
                    com.plant.eam.asset.domain.AssetErrors.CLASSIFICATION_INPUT_INVALID);
    }

    boolean enabled(String code) {
        return Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "select exists(select 1 from asset.asset_domain where code=? and enabled)",
                        Boolean.class,
                        code));
    }

    private List<ConfigItem> values() {
        return jdbc.query(
                "select code,name,description,enabled from asset.asset_domain order by code",
                (rs, n) -> {
                    Map<String, Object> content = new LinkedHashMap<>();
                    content.put("description", rs.getString("description"));
                    content.put("enabled", rs.getBoolean("enabled"));
                    return new ConfigItem(
                            rs.getString("code"), rs.getString("name"), content, null);
                });
    }

    private boolean sameValue(ConfigItem a, ConfigItem b) {
        // Q-460：配置包JSON省略null；缺省描述与显式null是同一规范值。
        return Objects.equals(a.name(), b.name())
                && Objects.equals(a.content().get("description"), b.content().get("description"))
                && Objects.equals(a.content().get("enabled"), b.content().get("enabled"));
    }

    private void validate(List<ConfigItem> items) {
        if (items == null) throw invalid();
        var codes = new HashSet<String>();
        for (var v : items) {
            if (v == null
                    || v.code() == null
                    || v.code().isBlank()
                    || v.code().length() > MAX_CODE_LENGTH
                    || !codes.add(v.code())
                    || v.name() == null
                    || v.name().isBlank()
                    || v.name().length() > MAX_NAME_LENGTH
                    || v.content() == null
                    || !Set.of("description", "enabled").containsAll(v.content().keySet())
                    || !(v.content().get("enabled") instanceof Boolean)) throw invalid();
            var description = v.content().get("description");
            if (description != null
                    && (!(description instanceof String s) || s.length() > MAX_DESCRIPTION_LENGTH))
                throw invalid();
        }
    }

    private ConfigPackageInvalidException invalid() {
        return new ConfigPackageInvalidException("资产域配置内容无效");
    }

    private UserPrincipal actor(String permission) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        if (!permissions.has(p.userId(), permission))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        var current = SecurityContextHolder.getContext().getAuthentication();
        if (current == null
                || !(current.getPrincipal() instanceof UserPrincipal now)
                || !p.userId().equals(now.userId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return p;
    }

    private void same(UserPrincipal p, String permission) {
        if (!p.userId().equals(actor(permission).userId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }
}
