package com.plant.eam.specialty.api;

import java.time.LocalDate;
import java.util.*;

/** 原件状态与禁用标记独立。此接口不签发许可，不判定外来设备准用。 */
public interface EquipmentInspectionApi {
    record InspectionBasis(
            UUID equipment,
            UUID registration,
            String evidence,
            LocalDate due,
            boolean blocked,
            List<UUID> outstanding,
            List<UUID> certificates) {}

    InspectionBasis basis(UUID equipment);
}
