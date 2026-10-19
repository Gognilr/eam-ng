package com.plant.eam.asset.app;

import com.plant.eam.common.security.NoDataScope;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Q-509：由已授权位置用例调用，只检查安全可行性，不返回设备业务详情。 */
@NoDataScope(reason = "位置维护用例已校验完整写范围，安装引用安全检查不能按设备查看范围漏掉占用；只返回布尔值")
final class LocationEquipmentOccupancy {
    private LocationEquipmentOccupancy() {}

    static boolean installed(JdbcTemplate jdbc, UUID id) {
        return !Boolean.FALSE.equals(
                jdbc.queryForObject(
                        "select exists(select 1 from asset.equipment where location_id=?)",
                        Boolean.class,
                        id));
    }
}
