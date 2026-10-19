package com.plant.eam.config.api;

/** Q-272：只允许维护动作更新已有最低 App 版本参数，不提供通用参数写入。 */
public interface MinimumAppVersionApi {
    ConfigParameterView raiseMinimumVersion(String minimumVersion);
}
