package com.plant.eam.asset.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Q-528：固定两个自有记录的完整写后回执；授权仍由原命令守卫负责。 */
@NoDataScope(reason = "Q-528：只在已授权命令事务内绑定设备/事件id冻结完整自有行，提交前调用原授权回调，不代替对象范围")
final class EquipmentCommandReceipts {
    private EquipmentCommandReceipts() {}

    static void beforeCommit(
            JdbcTemplate jdbc,
            ObjectMapper mapper,
            UUID equipmentId,
            UUID eventId,
            Runnable authorize) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw new BizException(CommonErrors.ACCESS_DENIED);
        JsonNode equipment = equipment(jdbc, mapper, equipmentId);
        JsonNode event = event(jdbc, mapper, equipmentId, eventId);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw new BizException(CommonErrors.ACCESS_DENIED);
                        authorize.run();
                        if (!equipment.equals(equipment(jdbc, mapper, equipmentId))
                                || !event.equals(event(jdbc, mapper, equipmentId, eventId)))
                            throw new BizException(CommonErrors.VERSION_CONFLICT);
                    }
                });
    }

    private static JsonNode equipment(JdbcTemplate jdbc, ObjectMapper mapper, UUID id) {
        var rows =
                jdbc.queryForList(
                        "select to_jsonb(e) from asset.equipment e where id=?", String.class, id);
        if (rows.size() != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        return mapper.readTree(rows.getFirst());
    }

    private static JsonNode event(
            JdbcTemplate jdbc, ObjectMapper mapper, UUID equipmentId, UUID eventId) {
        var rows =
                jdbc.queryForList(
                        "select to_jsonb(e) from asset.equipment_event e where id=? and equipment_id=?",
                        String.class,
                        eventId,
                        equipmentId);
        if (rows.size() != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        return mapper.readTree(rows.getFirst());
    }
}
