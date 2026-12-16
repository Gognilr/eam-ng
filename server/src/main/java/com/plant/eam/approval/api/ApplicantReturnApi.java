package com.plant.eam.approval.api;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** P2 §2.5：仅核对本次登录用户被退回的指定审批，返回实例到单据的映射，不授予业务读取或流转权限。 */
public interface ApplicantReturnApi {
    Map<UUID, UUID> returnedToMe(String docType, String gateCode, Collection<UUID> instanceIds);
}
