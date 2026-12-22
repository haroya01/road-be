package com.haroya.road.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class RequestHealthTest {
  private static final Instant NOW = Instant.parse("2026-12-22T10:59:00Z");

  @Test
  void forgetsHoursOlderThanADay() {
    var now = new AtomicReference<>(NOW);
    var health = new RequestHealth(now::get);
    health.record(true);
    health.record(false);
    assertThat(health.last(1)).isEqualTo(new RequestHealth.Counts(2, 1));
    now.set(NOW.plusSeconds(60));
    assertThat(health.last(1)).isEqualTo(new RequestHealth.Counts(0, 0));
    health.record(false);
    assertThat(health.last(24)).isEqualTo(new RequestHealth.Counts(3, 1));
    now.set(NOW.plusSeconds(24 * 3600));
    health.record(false);
    assertThat(health.last(24)).isEqualTo(new RequestHealth.Counts(2, 0));
  }
}
