package com.plant.eam.asset.app;

import com.plant.eam.org.spi.OrgQualificationLocationGuard;
import com.plant.eam.org.spi.OrgUnitUsageGuard;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Q-430：仅供组织拥有的SPI使用，不作为用户位置查询入口。 */
@Component
@com.plant.eam.common.security.NoDataScope(reason = "org拥有的使用/资格内部SPI；只查询位置引用或存在性，不开放用户查询入口")
public class LocationOrganizationAdapter
        implements OrgUnitUsageGuard, OrgQualificationLocationGuard {
    private final JdbcTemplate jdbc;

    public LocationOrganizationAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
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
}
