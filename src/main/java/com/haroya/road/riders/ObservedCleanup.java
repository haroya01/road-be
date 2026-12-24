package com.haroya.road.riders;

import java.util.concurrent.TimeUnit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class ObservedCleanup {
  private final Pieces pieces;
  private final Tickets tickets;
  private final HandledRecordings handled;

  ObservedCleanup(Pieces pieces, Tickets tickets, HandledRecordings handled) {
    this.pieces = pieces;
    this.tickets = tickets;
    this.handled = handled;
  }

  @Scheduled(initialDelay = 1, fixedDelay = 12, timeUnit = TimeUnit.HOURS)
  void run() {
    pieces.forget(tickets.today());
    handled.forget();
  }
}
