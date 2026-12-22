package com.haroya.road.riders;

import java.util.concurrent.TimeUnit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class ObservedCleanup {
  private final Pieces pieces;
  private final Tickets tickets;

  ObservedCleanup(Pieces pieces, Tickets tickets) {
    this.pieces = pieces;
    this.tickets = tickets;
  }

  @Scheduled(initialDelay = 1, fixedDelay = 12, timeUnit = TimeUnit.HOURS)
  void run() {
    pieces.forget(tickets.today());
  }
}
