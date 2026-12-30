package com.plant.eam.config.api;

/** 开关所属模块给出的服务端前置，不向配置模块暴露业务原件。 */
public interface FlagRequirement {
    String code();

    String blocked(long version, boolean enabling);
}
