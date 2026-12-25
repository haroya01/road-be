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
  private final PublishedTimes published;
  private final RiderDelays delays;

  ObservedCleanup(
      Folds folds,
      Tickets tickets,
      SigningKeys keys,
      HandledRecordings handled,
      PublishedTimes published,
      RiderDelays delays) {
    this.folds = folds;
    this.tickets = tickets;
    this.keys = keys;
    this.handled = handled;
    this.published = published;
    this.delays = delays;
  }

  @Scheduled(fixedDelay = 12, timeUnit = TimeUnit.HOURS)
  void prepare() {
    keys.prepare(tickets.today());
  }

  @Scheduled(fixedDelay = 5, timeUnit = TimeUnit.MINUTES)
  void forgetDelays() {
    delays.forget();
  }

  @Scheduled(initialDelay = 1, fixedDelay = 12, timeUnit = TimeUnit.HOURS)
  void run() {
    tickets.forget();
    folds.forget();
    handled.forget();
    folds.due().forEach(folds::fold);
    published.due().forEach(published::publish);
  }
}
