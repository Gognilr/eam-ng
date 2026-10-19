package com.plant.eam.asset.domain;

import com.plant.eam.asset.api.ModelView;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import java.util.UUID;

/** Q-503/Q-529：纯身份计算，不代替拥有方授权、范围、启用或参数校验。 */
public final class EquipmentModelSelection {
    private EquipmentModelSelection() {}

    public record Selection(UUID classId, UUID manufacturerId, UUID modelId) {}

    public static Selection requireMatches(
            UUID classId, UUID manufacturerId, UUID modelId, ModelView model) {
        if (classId == null || manufacturerId == null || modelId == null)
            throw new BizException(CommonErrors.BAD_REQUEST);
        if (model == null
                || model.id() == null
                || model.manufacturerId() == null
                || model.classId() == null) throw new BizException(CommonErrors.ACCESS_DENIED);
        // 规格：负责人Q-503，三项必须与可信型号快照严格一致，不能静默替换提交值。
        if (!modelId.equals(model.id())
                || !manufacturerId.equals(model.manufacturerId())
                || !classId.equals(model.classId()))
            throw new BizException(AssetErrors.EQUIPMENT_MODEL_MISMATCH);
        return new Selection(model.classId(), model.manufacturerId(), model.id());
    }
}
