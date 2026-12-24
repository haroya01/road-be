package com.haroya.road.riders;

import java.util.concurrent.TimeUnit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class ObservedCleanup {
  private final Folds folds;
  private final Tickets tickets;
  private final SigningKeys keys;
  private final HandledRecordings handled;

  ObservedCleanup(Folds folds, Tickets tickets, SigningKeys keys, HandledRecordings handled) {
    this.folds = folds;
    this.tickets = tickets;
    this.keys = keys;
    this.handled = handled;
  }

  @Scheduled(fixedDelay = 12, timeUnit = TimeUnit.HOURS)
  void prepare() {
    keys.prepare(tickets.today());
  }

  @Scheduled(initialDelay = 1, fixedDelay = 12, timeUnit = TimeUnit.HOURS)
  void run() {
    tickets.forget();
    folds.forget();
    handled.forget();
    folds.due().forEach(folds::fold);
  }
}
