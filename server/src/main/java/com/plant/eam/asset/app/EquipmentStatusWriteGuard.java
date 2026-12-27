package com.plant.eam.asset.app;

import com.plant.eam.asset.api.EquipmentRef;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Q-513/514/520：设备状态和维护内部写前置，无独立HTTP。 */
@Component
@NoDataScope(
        reason =
                "Q-513/514/520：既有写事务内固定status/record/edit权限、唯一EQUIPMENT归属方和对象WRITE前后复核；锁后同grant组织/专业/域校验，固定SQL绑定id")
public class EquipmentStatusWriteGuard {
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final DataScopeChecker access;
    private final List<DocScopeApi> ownership;

    public EquipmentStatusWriteGuard(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            UserScopeApi scopes,
            DataScopeChecker access,
            List<DocScopeApi> ownership) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.permissions = Objects.requireNonNull(permissions);
        this.scopes = Objects.requireNonNull(scopes);
        this.access = Objects.requireNonNull(access);
        this.ownership = List.copyOf(ownership);
    }

    public record LockedEquipment(UUID actorId, EquipmentRef equipment) {
        public LockedEquipment {
            Objects.requireNonNull(actorId);
            Objects.requireNonNull(equipment);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public LockedEquipment lock(UUID id, Integer version) {
        return lock(id, version, true, "asset:equipment:status");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public LockedEquipment lockForRecord(UUID id) {
        return lock(id, null, false, "asset:equipment:record");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public LockedEquipment lockForRecord(UUID id, Integer version) {
        return lock(id, version, true, "asset:equipment:record");
    }

    /** B01 §3.5：先核范围并锁定，再由命令区分原请求重放和新动作的版本校验。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public LockedEquipment lockForRunEvent(UUID id) {
        return lock(id, null, false, "asset:run-event:record");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public LockedEquipment lockForEdit(UUID id, Integer version) {
        return lock(id, version, true, "asset:equipment:edit");
    }

    /** Q-531：附件拥有方只核当前写权限和父锁，不能替代业务保存的请求版本。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public LockedEquipment lockForAttachment(UUID id) {
        return lock(id, null, false, "asset:equipment:edit");
    }

    /** Q-537/544：尚未插入的设备只按可信拟归属核WRITE，不能借不存在对象跳过范围。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID authorizeCreation(UUID id, UUID owner, String specialty, String domain) {
        UUID actor = actor();
        String permission = "asset:equipment:edit";
        check(actor, permission);
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || id == null
                || owner == null
                || specialty == null
                || domain == null) throw denied();
        int matches = 0;
        for (var provider : ownership) {
            if ("EQUIPMENT".equals(provider.docType())) matches++;
            check(actor, permission);
        }
        if (matches != 1) throw denied();
        var proposed = new DocumentScope(Set.of(owner), specialty, domain, true, true, true);
        if (!scope(actor, permission).includesDocument(id, proposed, true)) throw missing();
        check(actor, permission);
        return actor;
    }

    private LockedEquipment lock(
            UUID id, Integer version, boolean versionRequired, String permission) {
        UUID actor = actor();
        check(actor, permission);
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
        if (versionRequired && (version == null || version < 0))
            throw new BizException(CommonErrors.BAD_REQUEST);
        if (id == null) throw missing();
        int matches = 0;
        for (var provider : ownership) {
            if ("EQUIPMENT".equals(provider.docType())) matches++;
            check(actor, permission);
        }
        if (matches != 1) throw denied();
        var before = scope(actor, permission);
        access.requireWrite("EQUIPMENT", id);
        check(actor, permission);
        var rows = jdbc.query("select * from asset.equipment where id=? for update", this::row, id);
        check(actor, permission);
        if (rows.size() != 1) throw missing();
        var row = rows.getFirst();
        if (!id.equals(row.id())) throw denied();
        access.requireWrite("EQUIPMENT", id);
        var after = scope(actor, permission);
        var owned =
                new DocumentScope(
                        row.ownerOrgId() == null ? Set.of() : Set.of(row.ownerOrgId()),
                        row.specialtyCode(),
                        row.domainCode(),
                        true,
                        true,
                        true);
        if (!before.includesDocument(id, owned, true) || !after.includesDocument(id, owned, true))
            throw missing();
        check(actor, permission);
        if (versionRequired && row.version() != version)
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        return new LockedEquipment(actor, row);
    }

    private ScopeFilter scope(UUID actor, String permission) {
        var result = scopes.scopeOf(actor, "EQUIPMENT", true);
        check(actor, permission);
        if (result == null
                || !actor.equals(result.userId())
                || !"EQUIPMENT".equals(result.docType())) throw denied();
        return result;
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || user.userId() == null)
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return user.userId();
    }

    private void check(UUID expected, String permission) {
        if (!expected.equals(actor()) || !permissions.has(expected, permission)) throw denied();
        if (!expected.equals(actor())) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private EquipmentRef row(ResultSet rs, int index) throws SQLException {
        return new EquipmentRef(
                rs.getObject("id", UUID.class),
                rs.getString("equip_code"),
                rs.getString("name"),
                rs.getString("tag_no"),
                rs.getObject("location_id", UUID.class),
                rs.getObject("class_id", UUID.class),
                rs.getString("specialty_code"),
                rs.getString("domain_code"),
                rs.getObject("owner_org_id", UUID.class),
                rs.getObject("unit_id", UUID.class),
                rs.getString("use_status"),
                rs.getString("tech_status"),
                rs.getString("criticality"),
                rs.getBoolean("special_equipment"),
                rs.getBoolean("usage_blocked"),
                rs.getInt("version"),
                List.of());
    }
}
