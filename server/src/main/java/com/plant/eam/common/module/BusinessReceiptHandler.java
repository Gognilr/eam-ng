package com.plant.eam.common.module;

import java.util.UUID;

/** Q-644 新增的业务回执提供方。摘要仅取自服务端，不接受载荷自报。 */
public interface BusinessReceiptHandler extends SyncOperationHandler {
    Decision applyBound(
            SyncExecutionContext context,
            Operation operation,
            boolean timeSuspect,
            String requestDigest);

    boolean proves(
            UUID reviewer,
            UUID entity,
            UUID opId,
            UUID owner,
            UUID device,
            String digest,
            String decision);

    @Override
    default Decision apply(SyncExecutionContext context, Operation operation, boolean timeSuspect) {
        throw new IllegalStateException("缺少原操作摘要");
    }
}
