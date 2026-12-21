package com.haroya.road.season;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.Viewer;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneId;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RankingController {
  private final GeneralRankings rankings;
  private final QuestRankings quests;
  private final Clock clock;

  RankingController(GeneralRankings rankings, QuestRankings quests, Clock clock) {
    this.quests = quests;
    this.rankings = rankings;
    this.clock = clock.withZone(ZoneId.of("Asia/Tokyo"));
  }

  @GetMapping(value = "/api/rankings", params = "category=" + QuestRankings.CATEGORY)
  QuestRankings.Ranking monthlyQuests(
      Viewer viewer, @RequestParam(defaultValue = "") String month) {
    return quests.monthly(viewer, Season.parseMonth(month, YearMonth.now(clock)).toString());
  }

  @GetMapping("/api/rankings")
  GeneralRankings.Ranking ranking(
      Viewer viewer,
      @RequestParam @Nullable String category,
      @RequestParam @Nullable String month,
      @RequestParam @Nullable BigDecimal comparison) {
    var current = YearMonth.now(clock);
    if (month == null && !ScoreCategory.ALL_TIME.field.equals(category)) month = current.toString();
    return rankings.board(viewer, RankingEvent.of(category, month, current), comparison);
  }

  record Report(@Nullable String mark, @Nullable String category, @Nullable String month) {}

  @PostMapping("/api/rankings/reports")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void report(CurrentDevice device, @RequestBody Report body) {
    var event = RankingEvent.of(body.category(), body.month(), YearMonth.now(clock));
    rankings.report(device, event, body.mark());
  }
}
