package com.plant.eam.iam.api;

/** 仅在原事务中锁定当前受信终端，不提供按任意编号读取的能力。 */
public interface TerminalCapabilityApi {
    boolean lockNfc();
}
