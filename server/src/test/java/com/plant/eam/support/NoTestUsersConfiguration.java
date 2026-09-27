package com.plant.eam.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

@TestConfiguration(proxyBeanMethods = false)
public class NoTestUsersConfiguration {

    @Bean
    UserDetailsService noTestUsers() {
        return username -> {
            throw new UsernameNotFoundException("测试环境未配置用户");
        };
    }
}
