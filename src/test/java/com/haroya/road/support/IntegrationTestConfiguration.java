package com.haroya.road.support;

import io.queryaudit.core.contract.QueryContractScope;
import java.time.Clock;
import java.time.ZoneOffset;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.testcontainers.mysql.MySQLContainer;

@TestConfiguration(proxyBeanMethods = false)
class IntegrationTestConfiguration {
  @Bean(destroyMethod = "stop")
  @ServiceConnection
  MySQLContainer mysql() {
    return new TestMySQL();
  }

  @Bean
  TestClock testClock() {
    return new TestClock();
  }

  @Bean
  @Primary
  Clock integrationClock(TestClock clock) {
    return clock.withZone(ZoneOffset.UTC);
  }

  @Bean
  QueryContracts queryContracts(QueryContractScope scope) {
    return new QueryContracts(scope);
  }
}
