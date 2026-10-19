package com.plant.eam.ops.web;

import com.plant.eam.common.security.MaintenanceGate;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

@Configuration
class MaintenanceRequestFilterConfiguration {

    @Bean
    FilterRegistrationBean<MaintenanceRequestFilter> maintenanceRequestFilterRegistration(
            MaintenanceGate gate, ObjectMapper objectMapper) {
        var registration =
                new FilterRegistrationBean<>(new MaintenanceRequestFilter(gate, objectMapper));
        registration.setName("ops-maintenance-request-filter");
        registration.setOrder(0);
        return registration;
    }
}
