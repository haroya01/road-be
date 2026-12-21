package com.haroya.road.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.queryaudit.core.contract.QueryContractViolation;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.ScheduledTaskHolder;

@IntegrationTest
class IntegrationSupportTest {
  @RepeatedTest(2)
  void clockStartsAtSystemTimeAfterEachOverride(
      @Autowired Clock clock, @Autowired TestClock control) {
    Instant before = Instant.now();
    assertThat(clock.getZone()).isEqualTo(ZoneOffset.UTC);
    assertThat(clock.instant()).isBetween(before, Instant.now());
    control.set(Instant.EPOCH);
    assertThat(clock.instant()).isEqualTo(Instant.EPOCH);
  }

  @Test
  void rejectsMissingContract(@Autowired QueryContracts contracts) {
    assertThatThrownBy(() -> contracts.capture("unregistered", () -> null))
        .isInstanceOf(QueryContractViolation.class)
        .hasMessageContaining("unregistered");
  }

  @Test
  void rejectsMissingSql(@Autowired QueryContracts contracts) {
    assertThatThrownBy(() -> contracts.capture("flyway-history", () -> null))
        .isInstanceOf(QueryContractViolation.class);
  }

  @Test
  void registeredTasksHaveNoAutomaticExecution(@Autowired ScheduledTaskHolder tasks) {
    assertThat(tasks.getScheduledTasks())
        .isNotEmpty()
        .allSatisfy(task -> assertThat(task.nextExecution()).as(task.toString()).isNull());
  }

  @Test
  void detectsExtraSqlFromAnotherThread(
      @Autowired QueryContracts contracts, @Autowired JdbcTemplate jdbc) {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      assertThatThrownBy(
              () ->
                  contracts.capture(
                      "actuator-health",
                      () ->
                          executor
                              .submit(() -> jdbc.queryForObject("SELECT 1", Integer.class))
                              .get(10, TimeUnit.SECONDS)))
          .isInstanceOf(QueryContractViolation.class);
    }
  }

  @Test
  void rejectsOverlappingCapturesAndReleasesTheScope(@Autowired QueryContracts contracts)
      throws Exception {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      contracts.capture(
          "actuator-health",
          () -> {
            var concurrent = executor.submit(() -> contracts.capture("flyway-history", () -> null));
            assertThatThrownBy(() -> concurrent.get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
            return null;
          });
    }
    contracts.capture("actuator-health", () -> null);
  }
}
