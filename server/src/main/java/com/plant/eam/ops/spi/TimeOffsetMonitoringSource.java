package com.plant.eam.ops.spi;

/** 只读观测当前应用主机与指定厂内来源的偏差，不校时、不提供业务安全时间锚。 */
public interface TimeOffsetMonitoringSource {
    /** 单次来源不可用时返回空数值，不伪造零偏差。 */
    TimeOffsetSample sample();
}
