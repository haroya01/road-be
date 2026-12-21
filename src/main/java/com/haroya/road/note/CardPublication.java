package com.haroya.road.note;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.random.RandomGenerator;
import org.jspecify.annotations.Nullable;

final class CardPublication {
  private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");

  private CardPublication() {}

  static Instant choosePublishAt(
      Clock clock, @Nullable YearMonth writtenMonth, RandomGenerator random) {
    Instant receivedAt = clock.instant();
    YearMonth receivedMonth = YearMonth.from(receivedAt.atZone(TOKYO));
    if (writtenMonth != null && writtenMonth.isAfter(receivedMonth)) {
      throw new IllegalArgumentException("writtenMonth is after the receipt month");
    }

    YearMonth nextMonth = receivedMonth.plusMonths(1);
    long nextMonthStart = startMillis(nextMonth);
    long afterReceipt = receivedAt.toEpochMilli() + 1;
    if (receivedMonth.minusMonths(1).equals(writtenMonth) && afterReceipt < nextMonthStart) {
      return Instant.ofEpochMilli(random.nextLong(afterReceipt, nextMonthStart));
    }
    return Instant.ofEpochMilli(
        random.nextLong(nextMonthStart, startMillis(nextMonth.plusMonths(1))));
  }

  private static long startMillis(YearMonth month) {
    return month.atDay(1).atStartOfDay(TOKYO).toInstant().toEpochMilli();
  }
}
