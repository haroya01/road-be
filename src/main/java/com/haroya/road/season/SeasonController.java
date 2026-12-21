package com.haroya.road.season;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SeasonController {
  private final PublishedSeasons seasons;
  private final Clock clock;

  SeasonController(PublishedSeasons seasons, Clock clock) {
    this.seasons = seasons;
    this.clock = clock.withZone(ZoneId.of("Asia/Tokyo"));
  }

  @GetMapping("/api/seasons/current")
  Season current() {
    return seasons.current(YearMonth.now(clock));
  }

  record Past(String month, List<String> categories, List<Quest> quests, boolean finalized) {}

  @GetMapping("/api/seasons/past")
  List<Past> past() {
    var today = LocalDate.now(clock);
    var previous = YearMonth.from(today).minusMonths(1);
    return seasons.through(previous).stream()
        .map(
            s ->
                new Past(
                    s.month(),
                    s.categories(),
                    s.quests(),
                    today.getDayOfMonth() > 3 || !s.month().equals(previous.toString())))
        .toList();
  }
}
