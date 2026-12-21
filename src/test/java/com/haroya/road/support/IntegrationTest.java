package com.haroya.road.support;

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
      "management.endpoint.health.show-details=always"
    })
@Import(IntegrationTestConfiguration.class)
@ResourceLock("road-mysql")
@ExtendWith(TestClock.Reset.class)
public @interface IntegrationTest {}
