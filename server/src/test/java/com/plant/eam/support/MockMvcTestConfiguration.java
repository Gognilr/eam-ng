package com.plant.eam.support;

import java.util.Comparator;
import java.util.List;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@TestConfiguration
public class MockMvcTestConfiguration {

    @Bean
    @Lazy
    MockMvc mockMvc(
            WebApplicationContext applicationContext,
            List<FilterRegistrationBean<?>> filterRegistrations) {
        var builder =
                MockMvcBuilders.webAppContextSetup(applicationContext)
                        .apply(SecurityMockMvcConfigurers.springSecurity());
        filterRegistrations.stream()
                .filter(FilterRegistrationBean::isEnabled)
                .sorted(Comparator.comparingInt(FilterRegistrationBean::getOrder))
                .map(FilterRegistrationBean::getFilter)
                .forEach(filter -> builder.addFilters(filter));
        return builder.build();
    }
}
