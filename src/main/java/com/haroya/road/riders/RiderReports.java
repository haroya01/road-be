package com.haroya.road.riders;

import com.haroya.road.common.ApiException;
import java.time.Instant;
import java.time.LocalDate;
import org.springframework.stereotype.Component;

@Component
class RiderReports {
  static final int PER_DAY = 500;
  static final long BYTES_PER_DAY = 2_000_000_000;
  private LocalDate day = LocalDate.MIN;
  private int taken;
  private long bytes;

  synchronized void take(long size, Instant now) {
    var today = LocalDate.ofInstant(now, Tickets.TOKYO);
    if (!today.equals(day)) {
      day = today;
      taken = 0;
      bytes = 0;
    }
    if (taken >= PER_DAY || bytes + size > BYTES_PER_DAY)
      throw ApiException.tooMany("report_limit");
    taken++;
    bytes += size;
  }
}
