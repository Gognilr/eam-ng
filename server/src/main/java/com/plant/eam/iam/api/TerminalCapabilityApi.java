package com.plant.eam.iam.api;

/** 仅在原事务中锁定当前受信终端，不提供按任意编号读取的能力。 */
public interface TerminalCapabilityApi {
    boolean lockNfc();

    /** P4 下载还要登记本次同步，先按原归属串行锁定当前终端，含无需 NFC 的任务。 */
    boolean lockForPull();
}
