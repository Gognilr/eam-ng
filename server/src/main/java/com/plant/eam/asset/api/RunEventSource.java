package com.plant.eam.asset.api;

/** B01 §9。来源由服务端绑定，不是手工登记参数。 */
public enum RunEventSource {
    MANUAL,
    INSPECTION,
    SWITCH_TASK,
    IMPORT,
    INFERRED
}
