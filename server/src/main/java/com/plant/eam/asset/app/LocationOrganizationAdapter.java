package com.plant.eam.asset.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.org.spi.OrgQualificationLocationAccess;
import com.plant.eam.org.spi.OrgQualificationLocationGuard;
import com.plant.eam.org.spi.OrgUnitUsageGuard;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Q-430：仅供组织拥有的SPI使用，不作为用户位置查询入口。 */
@Component
@NoDataScope(reason = "组织占用和资格事实查内部引用，办理人关联经 LocationQueryService 逐位置核对读范围")
public class LocationOrganizationAdapter
        implements OrgUnitUsageGuard,
                OrgQualificationLocationGuard,
                OrgQualificationLocationAccess {
    private final JdbcTemplate jdbc;
    private final LocationQueryService locations;

    public LocationOrganizationAdapter(JdbcTemplate jdbc, LocationQueryService locations) {
        this.jdbc = jdbc;
        this.locations = locations;
    }

    @Override
    public boolean usedAsLocationOwner(UUID orgUnitId) {
        if (orgUnitId == null) {
            return false;
        }
        return Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "select exists(select 1 from asset.location where status='ACTIVE' and (owner_org_id=? or effective_owner_org_id=?))",
                        Boolean.class,
                        orgUnitId,
                        orgUnitId));
    }

    @Override
    public boolean allLocationsExist(List<UUID> locationIds) {
        if (locationIds == null
                || locationIds.isEmpty()
                || locationIds.stream().anyMatch(id -> id == null)) {
            return false;
        }
        return locationIds.stream()
                .distinct()
                .allMatch(
                        id ->
                                Boolean.TRUE.equals(
                                        jdbc.queryForObject(
                                                "select exists(select 1 from asset.location where id=? and status='ACTIVE')",
                                                Boolean.class,
                                                id)));
    }

    @Override
    public List<UUID> resolveActiveLocationCodes(List<String> locationCodes) {
        if (locationCodes == null
                || locationCodes.stream().anyMatch(code -> code == null || code.isBlank())) {
            return List.of();
        }
        return locationCodes.stream()
                .distinct()
                .flatMap(
                        code ->
                                jdbc
                                        .query(
                                                "select id from asset.location where code=? and status='ACTIVE'",
                                                (rs, row) -> rs.getObject(1, UUID.class),
                                                code)
                                        .stream())
                .distinct()
                .toList();
    }

    private record Target(UUID id, UUID owner) {
        boolean readable(ScopeFilter scope) {
            return LocationQueryService.includes(scope, id, owner);
        }
    }

    @Override
    public List<UUID> resolveReadableActiveCodes(List<String> codes) {
        if (codes.isEmpty()) return List.of();
        var scope = locations.readableScope();
        if (scope.isEmpty()) return List.of();
        var rows =
                jdbc.query(
                        """
                select l.id, l.effective_owner_org_id
                from unnest(?::varchar[]) with ordinality as input(code, seq)
                join asset.location l on l.code=input.code and l.status='ACTIVE'
                order by input.seq
                """,
                        (rs, n) ->
                                new Target(
                                        rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)),
                        new SqlArrayValue("varchar", codes.toArray()));
        if (rows.size() != codes.size()
                || !rows.stream().allMatch(row -> row.readable(scope.get()))) return List.of();
        return rows.stream().map(Target::id).toList();
    }

    @Override
    public Set<UUID> readableLocations(Collection<UUID> ids) {
        if (ids.isEmpty()) return Set.of();
        var scope = locations.readableScope();
        if (scope.isEmpty()) return Set.of();
        return targets(ids, false, false).stream()
                .filter(row -> row.readable(scope.get()))
                .map(Target::id)
                .collect(Collectors.toUnmodifiableSet());
    }

    private List<Target> targets(Collection<UUID> ids, boolean lock, boolean requireActive) {
        String sql =
                lock
                        ? "select id,effective_owner_org_id from asset.location where id=any(?::uuid[]) and (not ? or status='ACTIVE') order by id for share"
                        : "select id,effective_owner_org_id from asset.location where id=any(?::uuid[]) and (not ? or status='ACTIVE')";
        return jdbc.query(
                sql,
                (rs, n) -> new Target(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)),
                new SqlArrayValue("uuid", ids.toArray()),
                requireActive);
    }

    @Override
    public boolean lockReadableLocations(List<UUID> ids, boolean requireActive) {
        if (ids.isEmpty()
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !TransactionSynchronizationManager.isSynchronizationActive()) return false;
        var initial = locations.readableScope();
        if (initial.isEmpty()) return false;
        long expected = ids.stream().distinct().count();
        var candidates = targets(ids, false, requireActive);
        if (candidates.size() != expected
                || !candidates.stream().allMatch(row -> row.readable(initial.get()))) return false;
        var rows = targets(ids, true, requireActive);
        if (rows.size() != expected || !stillReadable(initial.get().userId(), rows)) return false;
        // 位置行锁保护属地和状态，提交前还要复核可能变化的办理人授权。
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (!stillReadable(initial.get().userId(), rows))
                            throw new BizException(CommonErrors.NOT_FOUND);
                    }
                });
        return true;
    }

    private boolean stillReadable(UUID actor, List<Target> rows) {
        return locations
                .readableScope()
                .filter(scope -> actor.equals(scope.userId()))
                .filter(scope -> rows.stream().allMatch(row -> row.readable(scope)))
                .isPresent();
    }
}
