package com.plant.eam.config.spi;

/** 配置模块的审计扩展点，由 audit 模块实现。 */
public interface ConfigAuditPort {
    void log(ConfigAuditEntry entry);
}
