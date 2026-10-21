package com.plant.eam.iam.api;

import java.util.UUID;

/** Q-585：内部后台责任主体证明，不创建登录会话、不授予业务范围。 */
public interface BackgroundActorApi {
    Proof prove(UUID actorId);

    interface Proof {
        UUID actorId();

        String operatorName();

        void verify();
    }
}
