package com.plant.eam.spare.app;

import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.iam.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.spare.api.SideAvailabilityApi;
import com.plant.eam.spare.api.SideAvailabilityApi.StockPosition;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class PartsCatalog implements com.plant.eam.file.spi.PrivateFileOwnerProvider {
    private final JdbcTemplate db;
    private final SideAvailabilityApi stock;
    private final PermissionApi rights;
    private final CurrentUserApi users;
    private final AuditApi audit;
    private final Clock clock;
    private final ObjectProvider<FileApi> files;
    private final DataScopeChecker access;
    private final UserQueryApi active;
    private final OrgQueryApi org;

    public PartsCatalog(
            JdbcTemplate db,
            SideAvailabilityApi stock,
            PermissionApi rights,
            CurrentUserApi users,
            AuditApi audit,
            Clock clock,
            ObjectProvider<FileApi> files,
            DataScopeChecker access,
            UserQueryApi active,
            OrgQueryApi org) {
        this.active = active;
        this.org = org;
        this.db = db;
        this.stock = stock;
        this.rights = rights;
        this.users = users;
        this.audit = audit;
        this.clock = clock;
        this.files = files;
        this.access = access;
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "ArchiveSubstituteLink")
    public record SubstituteLink(UUID id, UUID item, boolean mutual, boolean outgoing) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ArchiveCatalogPart")
    public record CatalogPart(
            StockPosition item,
            List<SubstituteLink> substitutes,
            List<UUID> photos,
            List<String> availableActions) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ArchivePartLink")
    public record PartLink(
            @jakarta.validation.constraints.NotNull UUID operation,
            UUID target,
            boolean mutual,
            UUID photo) {}

    private static BizException hidden() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    public String docType() {
        return "SPARE_ITEM";
    }

    private UUID actor() {
        var u = users.current();
        if (u.mustChangePassword()
                || u.deviceId() != null
                || u.personId() == null
                || u.orgUnitId() == null
                || !rights.has(u.id(), "spare:catalog:view")
                || active.user(u.id())
                        .filter(UserRef::active)
                        .filter(
                                r ->
                                        r.restrictedOrgId() == null
                                                && u.personId().equals(r.personId())
                                                && u.orgUnitId().equals(r.orgUnitId()))
                        .isEmpty()
                || !"ACTIVE".equals(org.person(u.personId()).status())
                || !org.currentPostOrgUnitIds(u.personId()).contains(u.orgUnitId())) throw hidden();
        return u.id();
    }

    public boolean canAccess(UUID user, UUID item) {
        return actor().equals(user)
                && stock.positions().stream().anyMatch(p -> p.itemId().equals(item));
    }

    public List<CatalogPart> list() {
        var who = actor();
        var positions = stock.positions();
        Set<UUID> allowed = new HashSet<>();
        positions.forEach(p -> allowed.add(p.itemId()));
        boolean edit =
                rights.has(who, "spare:catalog:edit") && rights.has(who, "spare:side:manage");
        return positions.stream()
                .map(
                        p ->
                                new CatalogPart(
                                        p,
                                        db
                                                .query(
                                                        """
            select id,case when item_id=? then substitute_id else item_id end,mutual,item_id=?
            from spare.substitute where active and (item_id=? or (mutual and substitute_id=?)) order by created_at
            """,
                                                        (r, n) ->
                                                                new SubstituteLink(
                                                                        r.getObject(1, UUID.class),
                                                                        r.getObject(2, UUID.class),
                                                                        r.getBoolean(3),
                                                                        r.getBoolean(4)),
                                                        p.itemId(),
                                                        p.itemId(),
                                                        p.itemId(),
                                                        p.itemId())
                                                .stream()
                                                .filter(l -> allowed.contains(l.item()))
                                                .toList(),
                                        db.queryForList(
                                                "select file_id from spare.item_photo where item_id=? order by created_at",
                                                UUID.class,
                                                p.itemId()),
                                        edit
                                                ? List.of("photo", "substitute", "disable")
                                                : List.of()))
                .toList();
    }

    private void writable(UUID item) {
        if (!canAccess(actor(), item)) throw hidden();
        var location =
                db.queryForObject(
                        "select s.location_id from spare.side_store s join spare.side_item i on i.store_id=s.id where i.id=? and s.enabled for update of i",
                        UUID.class,
                        item);
        access.requireWrite("ASSET_LOCATION", location);
    }

    public CatalogPart change(UUID id, String action, PartLink form) {
        var who = actor();
        if (!rights.has(who, "spare:catalog:edit") || !rights.has(who, "spare:side:manage"))
            throw hidden();
        if ("photo".equals(action) && form.photo() != null) {
            writable(id);
            if (db.update(
                            "insert into spare.item_photo(item_id,file_id,operation,created_by) values(?,?,?,?) on conflict do nothing",
                            id,
                            form.photo(),
                            form.operation(),
                            who)
                    == 1) {
                files.getObject().attachPrivate(form.photo(), docType(), id, "SPARE_IMAGE");
                if (!Set.of("image/jpeg", "image/png")
                        .contains(files.getObject().content(form.photo(), false).mimeType()))
                    throw hidden();
            } else if (!Boolean.TRUE.equals(
                    db.queryForObject(
                            "select exists(select 1 from spare.item_photo where item_id=? and file_id=? and operation=? and created_by=?)",
                            Boolean.class,
                            id,
                            form.photo(),
                            form.operation(),
                            who))) throw hidden();
        } else {
            UUID other = form.target();
            if (other == null || id.equals(other)) throw hidden();
            List.of(id, other).stream().sorted().forEach(this::writable);
            if ("substitute".equals(action)) {
                if (db.update(
                                        "insert into spare.substitute(item_id,substitute_id,mutual,operation,created_by) values(?,?,?,?,?) on conflict do nothing",
                                        id,
                                        other,
                                        form.mutual(),
                                        form.operation(),
                                        who)
                                == 0
                        && !Boolean.TRUE.equals(
                                db.queryForObject(
                                        """
                    select exists(select 1 from spare.substitute where item_id=? and substitute_id=? and mutual=? and operation=? and created_by=? and active)
                    """,
                                        Boolean.class,
                                        id,
                                        other,
                                        form.mutual(),
                                        form.operation(),
                                        who)))
                    throw new BizException(CommonErrors.VERSION_CONFLICT);
            } else if (!"disable".equals(action)
                    || db.update(
                                    """
                update spare.substitute set active=false,updated_at=?,updated_by=?,version=version+1
                where item_id=? and substitute_id=? and id=? and active
                """,
                                    OffsetDateTime.now(clock),
                                    who,
                                    id,
                                    other,
                                    form.operation())
                            != 1) throw hidden();
        }
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "spare.catalog." + action,
                                "spare",
                                docType(),
                                id,
                                who,
                                null,
                                "备件目录维护",
                                Map.of("record", form.operation())))
                == null) throw hidden();
        return list().stream()
                .filter(p -> id.equals(p.item().itemId()))
                .findFirst()
                .orElseThrow(PartsCatalog::hidden);
    }
}
