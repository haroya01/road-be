package com.haroya.road.support;

import io.queryaudit.core.contract.QueryContractScope;
import java.time.Clock;
import java.time.ZoneOffset;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.support.NoOpTaskScheduler;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.mysql.MySQLContainer;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@TestConfiguration(proxyBeanMethods = false)
class IntegrationTestConfiguration {
  @Bean
  TestS3 testS3() {
    return new TestS3();
  }

  @Bean
  DynamicPropertyRegistrar photoBucket(TestS3 s3) {
    return registry -> registry.add("photos.bucket", () -> s3.bucket);
  }

  @Bean
  @Primary
  S3Client testClient(TestS3 s3) {
    return s3.client();
  }

  @Bean
  @Primary
  S3Presigner testPresigner(TestS3 s3) {
    return s3.presigner();
  }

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
  NoOpTaskScheduler taskScheduler() {
    return new NoOpTaskScheduler();
  }

  @Bean
  QueryContracts queryContracts(QueryContractScope scope) {
    return new QueryContracts(scope);
  }
}
