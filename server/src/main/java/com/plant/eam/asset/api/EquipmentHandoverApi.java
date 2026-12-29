package com.plant.eam.asset.api;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;

/** 仅由项目按同一份移交草稿发起，资产端保留建档复核和变动审批。 */
public interface EquipmentHandoverApi {
    UUID submitReview(UUID project,EquipmentCreateRequest input);
    EquipmentCreatedRef createFromHandover(UUID project,EquipmentCreateRequest input);
    UUID requestScrap(UUID project,UUID equipment,String reason);
}
