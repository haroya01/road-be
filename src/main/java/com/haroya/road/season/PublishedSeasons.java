package com.haroya.road.season;

import jakarta.annotation.PostConstruct;
import java.time.YearMonth;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
class PublishedSeasons {
  private static final YearMonth FIRST = YearMonth.of(2026, 11);
  private static final YearMonth LAST = YearMonth.of(2027, 12);
  private final SeasonQuery query;

  PublishedSeasons(SeasonQuery query) {
    this.query = query;
  }

  @PostConstruct
  void verify() {
    range(FIRST, LAST);
  }

  Season current(YearMonth month) {
    var matches = range(month, month);
    if (matches.isEmpty()) throw SeasonError.UNAVAILABLE.exception();
    return matches.getFirst();
  }

  List<Season> through(YearMonth previous) {
    return range(FIRST, previous);
  }

  private List<Season> range(YearMonth first, YearMonth last) {
    var seasons =
        query.range(first.isBefore(FIRST) ? FIRST : first, last.isAfter(LAST) ? LAST : last);
    for (var season : seasons) {
      if (!season.equals(defaults(season.month()))) {
        throw new IllegalStateException("Changed season " + season.month());
      }
    }
    return seasons;
  }

  private static Season defaults(String month) {
    return new Season(
        month,
        List.of("stations", "dayDistance"),
        List.of(
            new Quest(month + "-odakyu", "小田急線に乗る", "小田原線", "rideLine", "小田急電鉄/小田原線", null),
            Quest.winter(month)
                ? new Quest(month + "-distance", "100km乗る", null, "distance", null, 100)
                : new Quest(month + "-ten", "10駅で降りる", null, "visitStations", null, 10),
            new Quest(month + "-kanagawa", "神奈川県で降りる", null, "visitPrefecture", "神奈川県", null)));
  }
}
