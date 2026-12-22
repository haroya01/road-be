package com.haroya.road.support;

import com.haroya.road.config.TestSecurityConfiguration;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "query-audit.contracts.path=src/test/resources/query-contracts",
      "management.endpoint.health.show-details=always",
      "spring.datasource.hikari.minimum-idle=0",
      "spring.datasource.hikari.idle-timeout=10000"
    })
@Import({IntegrationTestConfiguration.class, TestSecurityConfiguration.class})
@ResourceLock("road-mysql")
@ExtendWith({TestClock.Reset.class, RequestRoutesReset.class})
public @interface IntegrationTest {}
