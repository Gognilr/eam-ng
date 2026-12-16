package com.plant.eam.asset.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Q-510：仅由已完成完整位置旧/新写范围验证的本模块命令调用。 */
@NoDataScope(reason = "设备属地/装置是已授权位置的自动派生值，来源仅为服务端完整子树；同事务自有表同步，不返回设备业务数据")
final class LocationInstalledEquipmentSynchronization {
    private LocationInstalledEquipmentSynchronization() {}

    static List<UUID> refresh(
            JdbcTemplate jdbc, List<UUID> locations, UUID actor, OffsetDateTime at) {
        transaction();
        String ids = ids(locations);
        jdbc.queryForList(
                "select id from asset.equipment where location_id=any(?::uuid[]) order by id for update",
                UUID.class,
                ids);
        return jdbc.queryForList(
                """
                update asset.equipment e set owner_org_id=l.effective_owner_org_id,unit_id=l.unit_id,
                  updated_by=?,updated_at=?,version=e.version+1
                from asset.location l
                where l.id=e.location_id and l.id=any(?::uuid[])
                  and (e.owner_org_id,e.unit_id) is distinct from (l.effective_owner_org_id,l.unit_id)
                returning e.id
                """,
                UUID.class,
                actor,
                at,
                ids);
    }

    static void verify(JdbcTemplate jdbc, List<UUID> locations) {
        transaction();
        Boolean mismatch =
                jdbc.queryForObject(
                        """
                select exists(select 1 from asset.equipment e join asset.location l on l.id=e.location_id
                  where l.id=any(?::uuid[])
                    and (e.owner_org_id,e.unit_id) is distinct from (l.effective_owner_org_id,l.unit_id))
                """,
                        Boolean.class,
                        ids(locations));
        if (!Boolean.FALSE.equals(mismatch)) throw new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private static String ids(List<UUID> locations) {
        return locations.stream()
                .distinct()
                .sorted()
                .map(UUID::toString)
                .collect(Collectors.joining(",", "{", "}"));
    }

    private static void transaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }
}
