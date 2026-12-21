package com.haroya.road.config;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

@TestConfiguration(proxyBeanMethods = false)
public class TestSecurityConfiguration {
  @Bean
  @Order(35)
  SecurityFilterChain testChain(HttpSecurity http) throws Exception {
    return SecurityConfiguration.stateless(http, pathPattern("/test/**"));
  }
}
