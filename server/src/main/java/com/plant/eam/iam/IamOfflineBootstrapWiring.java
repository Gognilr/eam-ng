package com.plant.eam.iam;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.*;
import com.plant.eam.iam.app.InitialAdministratorService;
import com.plant.eam.iam.app.PasswordPolicyService;
import com.plant.eam.iam.infra.WindowsLocalBootstrapOperator;
import com.plant.eam.iam.spi.InitialAdministratorRoleGrant;
import com.plant.eam.iam.spi.LocalBootstrapOperator;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

@Configuration(proxyBeanMethods = false)
@Profile("offline-bootstrap")
@org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication
public class IamOfflineBootstrapWiring {
    @Bean
    public LocalBootstrapOperator localBootstrapOperator() {
        return new WindowsLocalBootstrapOperator();
    }

    @Bean
    EamModule offlineIamModule() {
        return new IamModuleDescriptor();
    }

    @Bean
    InitialAdministratorApi initialAdministratorApi(
            JdbcTemplate jdbc,
            ObjectProvider<LocalBootstrapOperator> operators,
            ObjectProvider<InitialAdministratorRoleGrant> grants,
            ParamApi parameters,
            AuditApi audit,
            Clock clock,
            Ids ids) {
        return new InitialAdministratorService(
                jdbc,
                operators,
                grants,
                new PasswordPolicyService(parameters),
                Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8(),
                audit,
                clock,
                ids);
    }
}
