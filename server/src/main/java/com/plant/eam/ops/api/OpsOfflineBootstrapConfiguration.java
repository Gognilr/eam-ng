package com.plant.eam.ops.api;

import com.plant.eam.common.module.EamModule;
import com.plant.eam.ops.OpsModuleDescriptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** 只导出实际权限声明；离线入口不启动运维服务、调度或 Web。 */
@Configuration(proxyBeanMethods = false)
@Profile("offline-bootstrap")
@org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication
public class OpsOfflineBootstrapConfiguration {
    @Bean
    EamModule offlineOpsModule() {
        return new OpsModuleDescriptor();
    }
}
