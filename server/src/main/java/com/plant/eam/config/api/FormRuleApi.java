package com.plant.eam.config.api;

import java.util.Map;

/** 供 Web、移动端和业务模块共用的表单规则接口。 */
public interface FormRuleApi {
    EffectiveForm effective(String formCode, String channel);

    FormValidationResult validate(String formCode, String channel, Map<String, ?> payload);
}
