package com.haroya.road.odpt;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Set;

record ServiceDay(LocalDate date, String calendar, String separate, boolean unverified) {
  static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
  private static final Set<String> HOLIDAYS =
      Set.of(
          "2026-01-01",
          "2026-01-12",
          "2026-02-11",
          "2026-02-23",
          "2026-03-20",
          "2026-04-29",
          "2026-05-03",
          "2026-05-04",
          "2026-05-05",
          "2026-05-06",
          "2026-07-20",
          "2026-08-11",
          "2026-09-21",
          "2026-09-22",
          "2026-09-23",
          "2026-10-12",
          "2026-11-03",
          "2026-11-23",
          "2027-01-01",
          "2027-01-11",
          "2027-02-11",
          "2027-02-23",
          "2027-03-21",
          "2027-03-22",
          "2027-04-29",
          "2027-05-03",
          "2027-05-04",
          "2027-05-05",
          "2027-07-19",
          "2027-08-11",
          "2027-09-20",
          "2027-09-23",
          "2027-10-11",
          "2027-11-03",
          "2027-11-23");

  static ServiceDay at(Instant now) {
    return on(dateAt(now));
  }

  static LocalDate dateAt(Instant time) {
    return time.atZone(TOKYO).minusHours(3).toLocalDate();
  }

  static ServiceDay on(LocalDate date) {
    boolean special =
        (date.getMonthValue() == 12 && date.getDayOfMonth() >= 30)
            || (date.getMonthValue() == 1 && date.getDayOfMonth() <= 3);
    boolean holiday =
        special || date.getDayOfWeek().getValue() == 7 || HOLIDAYS.contains(date.toString());
    boolean saturday = !holiday && date.getDayOfWeek().getValue() == 6;
    String calendar = holiday || saturday ? "SaturdayHoliday" : "Weekday";
    String separate = holiday ? "Holiday" : saturday ? "Saturday" : calendar;
    return new ServiceDay(date, calendar, separate, special || date.getYear() > 2027);
  }

  int second(Instant now) {
    return (int) ChronoUnit.SECONDS.between(date.atStartOfDay(TOKYO), now.atZone(TOKYO));
  }

  int minute(Instant now) {
    return second(now) / 60;
  }
}
