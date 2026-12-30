package com.plant.eam.spare.app;

import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.spare.api.SideAvailabilityApi;
import com.plant.eam.spare.api.SideStockApi;
import com.plant.eam.spare.api.SideStockChoices;
import com.plant.eam.spare.domain.StockErrors;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class SideStockService implements SideStockApi, SideStockChoices, SideAvailabilityApi {
    @Override
    @Transactional(readOnly = true)
    public List<StockPosition> positions() {
        var u = actor();
        var result = new ArrayList<StockPosition>();
        for (var owner : new LinkedHashSet<>(org.currentPostOrgUnitIds(u.personId()))) {
            if (!"ACTIVE".equals(org.unit(owner).status())) continue;
            db.query(
                    """
                    select s.location_id,s.id,s.name,i.id,i.inv_code,i.item_name,i.unit,i.qty,coalesce(i.updated_at,i.created_at)
                    from spare.side_store s join spare.side_item i on i.store_id=s.id
                    where s.enabled and s.owner_org_id=? order by s.name,s.id,i.item_name,i.id
                    """,
                    (org.springframework.jdbc.core.RowCallbackHandler)
                            rs -> {
                                if (scope.canRead("ASSET_LOCATION", rs.getObject(1, UUID.class)))
                                    result.add(
                                            new StockPosition(
                                                    rs.getObject(2, UUID.class),
                                                    rs.getString(3),
                                                    rs.getObject(4, UUID.class),
                                                    rs.getString(5),
                                                    rs.getString(6),
                                                    rs.getString(7),
                                                    rs.getBigDecimal(8),
                                                    rs.getObject(9, OffsetDateTime.class)));
                            },
                    owner);
        }
        return List.copyOf(result);
    }

    private static final int QUANTITY_SCALE = 4; // B02 side_item.qty numeric(14,4)
    private final JdbcTemplate db;
    private final Clock clock;
    private final DataScopeChecker scope;
    private final PermissionApi permissions;
    private final OrgQueryApi org;

    public SideStockService(
            JdbcTemplate db,
            Clock clock,
            DataScopeChecker scope,
            PermissionApi permissions,
            OrgQueryApi org) {
        this.db = db;
        this.clock = clock;
        this.scope = scope;
        this.permissions = permissions;
        this.org = org;
    }

    private static BizException hidden() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private UserPrincipal actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal u)
                || !permissions.has(u.userId(), "spare:side:view")) throw hidden();
        return u;
    }

    @Transactional
    public Balance read(UUID store, UUID item) {
        var u = actor();
        var rows =
                db.query(
                        """
 select s.location_id,s.owner_org_id,i.item_name,i.unit,i.qty from spare.side_store s join spare.side_item i on s.id=i.store_id
 where s.enabled and s.id=? and i.id=? for update of i
 """,
                        (rs, n) -> {
                            UUID owner = rs.getObject(2, UUID.class);
                            if (!org.currentPostOrgUnitIds(u.personId()).contains(owner))
                                throw hidden();
                            scope.requireRead("ASSET_LOCATION", rs.getObject(1, UUID.class));
                            return new Balance(
                                    rs.getString(3), rs.getString(4), rs.getBigDecimal(5));
                        },
                        store,
                        item);
        if (rows.size() != 1) throw hidden();
        return rows.getFirst();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID post(UUID order, String number, Change c) {
        var u = actor();
        if (!permissions.has(u.userId(), "spare:side:manage")
                || !permissions.has(u.userId(), "maint:wo:execute")) throw hidden();
        scope.requireWrite("WO", order);
        if (c == null
                || c.quantity() == null
                || c.quantity().signum() <= 0
                || c.quantity().scale() > QUANTITY_SCALE
                || c.change() == null
                || c.line() == null) throw conflict();
        var stock = read(c.store(), c.item());
        var old =
                db.queryForList(
                        "select id,wo_id,wo_no,wo_part_id,item_id,store_id,qty,original_txn_id from spare.side_txn where source_change_id=?",
                        c.change());
        if (!old.isEmpty()) {
            var t = old.getFirst();
            if (!order.equals(t.get("wo_id"))
                    || !number.equals(t.get("wo_no"))
                    || !c.line().equals(t.get("wo_part_id"))
                    || !c.item().equals(t.get("item_id"))
                    || !c.store().equals(t.get("store_id"))
                    || c.quantity().compareTo((BigDecimal) t.get("qty")) != 0
                    || !Objects.equals(c.original(), t.get("original_txn_id"))) throw conflict();
            return (UUID) t.get("id");
        }
        boolean back = c.original() != null;
        if (back) {
            var remain =
                    db.queryForList(
                            """
 select t.qty-coalesce((select sum(qty) from spare.side_txn where original_txn_id=t.id),0)
 from spare.side_txn t where t.id=? and t.wo_id=? and t.wo_part_id=? and t.item_id=? and t.store_id=? and t.direction='OUT'
 """,
                            BigDecimal.class,
                            c.original(),
                            order,
                            c.line(),
                            c.item(),
                            c.store());
            if (remain.size() != 1 || remain.getFirst().compareTo(c.quantity()) < 0)
                throw conflict();
        }
        var after =
                back ? stock.quantity().add(c.quantity()) : stock.quantity().subtract(c.quantity());
        if (after.signum() < 0) throw new BizException(StockErrors.INSUFFICIENT);
        var at = OffsetDateTime.now(clock);
        if (db.update(
                        "update spare.side_item set qty=?,version=version+1,updated_at=?,updated_by=? where id=? and store_id=? and qty=?",
                        after,
                        at,
                        u.userId(),
                        c.item(),
                        c.store(),
                        stock.quantity())
                != 1) throw conflict();
        return db.queryForObject(
                """
 insert into spare.side_txn(store_id,item_id,direction,qty,qty_after,txn_at,created_at,created_by,wo_id,wo_no,wo_part_id,source_change_id,original_txn_id)
 values(?,?,?,?,?,?,?,?,?,?,?,?,?) returning id
 """,
                UUID.class,
                c.store(),
                c.item(),
                back ? "RETURN" : "OUT",
                c.quantity(),
                after,
                at,
                at,
                u.userId(),
                order,
                number,
                c.line(),
                c.change(),
                c.original());
    }

    @Override
    @Transactional(readOnly = true)
    public List<SideChoice> choices() {
        var u = actor();
        if (!permissions.has(u.userId(), "spare:side:manage")) throw hidden();
        List<SideChoice> result = new ArrayList<>();
        for (UUID owner : new LinkedHashSet<>(org.currentPostOrgUnitIds(u.personId()))) {
            var stores =
                    db.queryForList(
                            "select id,location_id from spare.side_store where enabled and owner_org_id=? order by name,id",
                            owner);
            for (var store : stores) {
                if (!scope.canRead("ASSET_LOCATION", (UUID) store.get("location_id"))) continue;
                result.addAll(
                        db.query(
                                """
                   select s.id,s.name,i.id,i.item_name,i.unit from spare.side_store s join spare.side_item i on i.store_id=s.id
                   where s.id=? and s.enabled and s.location_id=? and s.owner_org_id=? order by i.item_name,i.id
                   """,
                                (rs, n) ->
                                        new SideChoice(
                                                rs.getObject(1, UUID.class),
                                                rs.getString(2),
                                                rs.getObject(3, UUID.class),
                                                rs.getString(4),
                                                rs.getString(5)),
                                store.get("id"),
                                store.get("location_id"),
                                owner));
            }
        }
        return List.copyOf(result);
    }
}
