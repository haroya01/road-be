package com.haroya.road.odpt;

import com.haroya.road.common.ApiException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
class DelayWatch {
  private static final Set<String> OPERATORS = Set.of("JR-East", "Keio", "Tobu", "Toei");
  private final OdptRelay relay;
  private final FeedStore store;
  private final FeedPolicy policy;
  private final Clock clock;
  private final LocalDate until;
  private final Map<String, DelaySteps> steps = new HashMap<>();
  private final AtomicBoolean busy = new AtomicBoolean();

  DelayWatch(
      OdptRelay relay,
      FeedStore store,
      FeedPolicy policy,
      Clock clock,
      @Value("${road.delay-steps-until:}") String until) {
    this.relay = relay;
    this.store = store;
    this.policy = policy;
    this.clock = clock;
    this.until = until.isBlank() ? null : LocalDate.parse(until);
  }

  boolean open(Instant now) {
    if (until == null || policy.once()) return false;
    var local = now.atZone(DelaySteps.TOKYO);
    int hour = local.getHour();
    return local.toLocalDate().isBefore(until)
        && ((hour >= 7 && hour < 10) || (hour >= 17 && hour < 23));
  }

  @Scheduled(initialDelay = 60, fixedDelay = 60, timeUnit = TimeUnit.SECONDS)
  void run() {
    if (open(clock.instant()) && busy.compareAndSet(false, true))
      Thread.ofVirtual()
          .start(
              () -> {
                try {
                  collect();
                } finally {
                  busy.set(false);
                }
              });
  }

  void collect() {
    if (!open(clock.instant())) return;
    try {
      relay
          .batches(OPERATORS)
          .forEach(
              (operator, batch) -> {
                var found =
                    steps
                        .computeIfAbsent(operator.id(), id -> new DelaySteps())
                        .update(batch.items(), batch.fetched());
                if (!found.isEmpty()) store.addSteps(operator.challenge(), found);
              });
    } catch (ApiException | DataAccessException | TransactionException unavailable) {
      steps.clear();
    }
  }
}
