package com.plant.eam.approval.api;

import java.util.Optional;
import java.util.UUID;

/** Q-583：内部完成事实证明，无HTTP/用户档案查询；不授予后台业务写权限或执行身份。 */
public interface ApprovalCompletionProofApi {
    /** 仅在调用方的真实写事务内核完整已持久化事件；无真实记录或字段不匹配返回空。 */
    Optional<Proof> prove(ApprovalCompleted completion);

    interface Proof {
        UUID completionId();

        /** 校验同一实际事务及真实完成记录，禁止跨事务借用。 */
        void verify();
    }
}
