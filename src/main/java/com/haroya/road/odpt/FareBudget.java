package com.haroya.road.odpt;

import java.time.Instant;
import java.time.InstantSource;

final class FareBudget {
  static final int PER_MINUTE = 30;
  static final int PER_DAY = 3000;
  private final InstantSource clock;
  private long minute;
  private long day;
  private int inMinute;
  private int inDay;

  FareBudget(InstantSource clock) {
    this.clock = clock;
  }

  synchronized void take() {
    Instant now = clock.instant();
    long thisMinute = Math.floorDiv(now.getEpochSecond(), 60);
    long thisDay = Math.floorDiv(now.getEpochSecond(), 86400);
    if (thisMinute != minute) inMinute = 0;
    if (thisDay != day) inDay = 0;
    minute = thisMinute;
    day = thisDay;
    if (inMinute >= PER_MINUTE || inDay >= PER_DAY) throw OdptError.UNAVAILABLE.exception();
    inMinute++;
    inDay++;
  }
}
