package com.plant.eam.asset.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;

/** B01 §3.6 单码简卡。缺少对应对象时省略相关字段。 */
public record AssetScanView(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "本次在线查询时点")
                OffsetDateTime asOf,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Installation installation,
        String locationCode,
        String tagNo,
        String locationName,
        String equipCode,
        String equipmentName,
        String useStatus,
        String ownerOrgName,
        String specialtyCode,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) RepairStatus repairStatus,
        @Schema(description = "最近一次有效维修关闭履历的发生时间") OffsetDateTime lastRepairAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) InspectionStatus inspectionStatus) {
    public enum Installation {
        INSTALLED,
        NOT_INSTALLED,
        REMOVED,
        VACANT
    }

    public enum RepairStatus {
        RECORDED,
        NO_RECORD,
        NOT_APPLICABLE
    }

    public enum InspectionStatus {
        SOURCE_UNAVAILABLE,
        NOT_APPLICABLE
    }
}
