package com.haroya.road.device;

import com.haroya.road.common.ApiException;
import java.time.Instant;

final class AppleLimit {
  private final int maximum;
  private int used;
  private long minute = Long.MIN_VALUE;

  AppleLimit(int maximum) {
    this.maximum = maximum;
  }

  synchronized void check(Instant now) {
    long current = now.getEpochSecond() / 60;
    if (current != minute) {
      minute = current;
      used = 0;
    }
    if (used >= maximum) throw ApiException.tooMany("apple_limit");
    used++;
  }
}
