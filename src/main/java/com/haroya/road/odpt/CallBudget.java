package com.haroya.road.odpt;

import java.time.Instant;
import java.time.InstantSource;

final class CallBudget {
  private final InstantSource clock;
  private final int perMinute;
  private final int perDay;
  private long minute;
  private long day;
  private int inMinute;
  private int inDay;

  CallBudget(InstantSource clock, int perMinute, int perDay) {
    this.clock = clock;
    this.perMinute = perMinute;
    this.perDay = perDay;
  }

  synchronized void take() {
    Instant now = clock.instant();
    long thisMinute = Math.floorDiv(now.getEpochSecond(), 60);
    long thisDay = Math.floorDiv(now.getEpochSecond(), 86400);
    if (thisMinute != minute) inMinute = 0;
    if (thisDay != day) inDay = 0;
    minute = thisMinute;
    day = thisDay;
    if (inMinute >= perMinute || inDay >= perDay) throw OdptError.UNAVAILABLE.exception();
    inMinute++;
    inDay++;
  }
}
