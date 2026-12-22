package com.haroya.road.common.web;

import java.time.Instant;
import java.time.InstantSource;

public final class RequestHealth {
  private static final int HOURS = 24;
  private final InstantSource clock;
  private final long[] hours = new long[HOURS];
  private final long[] requests = new long[HOURS];
  private final long[] faults = new long[HOURS];

  RequestHealth(InstantSource clock) {
    this.clock = clock;
  }

  public record Counts(long requests, long faults) {}

  synchronized void record(boolean fault) {
    long hour = hour(clock.instant());
    int slot = (int) (hour % HOURS);
    if (hours[slot] != hour) {
      hours[slot] = hour;
      requests[slot] = 0;
      faults[slot] = 0;
    }
    requests[slot]++;
    if (fault) faults[slot]++;
  }

  public synchronized Counts last(int span) {
    long now = hour(clock.instant());
    long all = 0, failed = 0;
    for (int i = 0; i < HOURS; i++) {
      if (hours[i] > now || hours[i] <= now - span) continue;
      all += requests[i];
      failed += faults[i];
    }
    return new Counts(all, failed);
  }

  private static long hour(Instant time) {
    return time.getEpochSecond() / 3600;
  }
}
