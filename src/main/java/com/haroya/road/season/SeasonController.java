package com.haroya.road.season;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.Viewer;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
class SeasonController {
  private final PublishedSeasons seasons;
  private final Clock clock;
  private final Scores scores;
  private final QuestRankings rankings;

  SeasonController(PublishedSeasons seasons, Clock clock, Scores scores, QuestRankings rankings) {
    this.rankings = rankings;
    this.scores = scores;
    this.seasons = seasons;
    this.clock = clock.withZone(ZoneId.of("Asia/Tokyo"));
  }

  @GetMapping("/api/seasons/current")
  Season current() {
    return seasons.current(YearMonth.now(clock));
  }

  @GetMapping("/api/rankings")
  QuestRankings.Ranking ranking(
      Viewer viewer,
      @RequestParam(required = false) String category,
      @RequestParam(defaultValue = "") String month) {
    if (!QuestRankings.CATEGORY.equals(category)) throw SeasonError.CATEGORY.exception();
    return rankings.monthly(viewer, Season.parseMonth(month, YearMonth.now(clock)).toString());
  }

  record Uploaded(String month) {}

  @PutMapping("/api/me/scores")
  Uploaded upload(CurrentDevice device, @RequestBody JsonNode body) {
    var upload = ScoreUpload.from(body, LocalDate.now(clock));
    scores.replace(device.id(), upload);
    return new Uploaded(upload.month().toString());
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
                    Season.closed(YearMonth.parse(s.month()), today)))
        .toList();
  }
}
