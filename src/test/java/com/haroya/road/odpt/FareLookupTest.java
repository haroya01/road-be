package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.common.ApiException;
import com.haroya.road.support.TestClock;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class FareLookupTest {
  private static final Instant NOW = Instant.parse("2026-12-22T09:00:00Z");
  private final TestClock clock = new TestClock();
  private final CallBudget budget =
      new CallBudget(clock, FareLookup.PER_MINUTE, FareLookup.PER_DAY);

  @Test
  void fareQuestionsToTheProviderAreCapped() {
    clock.set(NOW);
    for (int i = 0; i < 30; i++) budget.take();
    assertThatThrownBy(budget::take).isInstanceOf(ApiException.class);
    clock.set(NOW.plusSeconds(60));
    budget.take();
  }

  @Test
  void aNewMinuteDoesNotResetTheDailyLimit() {
    for (int i = 0; i < 3000; i++) {
      clock.set(NOW.plusSeconds(i * 3L));
      budget.take();
    }
    clock.set(NOW.plusSeconds(9000));
    assertThatThrownBy(budget::take).isInstanceOf(ApiException.class);
    clock.set(Instant.parse("2026-12-23T00:00:00Z"));
    budget.take();
  }
}
