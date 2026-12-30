package com.plant.eam.integration.api;

/** 业务侧只读取开关、档位和健康状态。 */
public interface IntegrationModeApi {
    record Mode(boolean enabled, String mode, String status) {}

    Mode mode(String code);
}
