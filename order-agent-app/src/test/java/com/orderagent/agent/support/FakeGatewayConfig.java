package com.orderagent.agent.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

@TestConfiguration(proxyBeanMethods = false)
public class FakeGatewayConfig {

    @Bean
    @Primary
    public FakeOrderToolGateway fakeOrderToolGateway(JdbcTemplate jdbcTemplate) {
        return new FakeOrderToolGateway(jdbcTemplate);
    }
}
