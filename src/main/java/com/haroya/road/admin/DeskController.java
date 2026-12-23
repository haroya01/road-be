package com.haroya.road.admin;

import com.haroya.road.common.Tally;
import com.haroya.road.device.api.Accounts;
import com.haroya.road.odpt.api.FeedAccess;
import com.haroya.road.odpt.api.FeedReport;
import com.haroya.road.riders.api.Recordings;
import com.haroya.road.riders.api.Timetables;
import com.haroya.road.riders.api.Timetables.Departure;
import com.haroya.road.riders.api.Timetables.Surveyed;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
@ConditionalOnBooleanProperty("road.admin.enabled")
class DeskController {
  private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
  private static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("M.d HH:mm").withZone(TOKYO);
  private static final Duration BACKUP_DUE = Duration.ofHours(26);
  private static final Map<Integer, String> LINKS = Map.of(1, "/admin/people", 6, "/admin/cases");
  private static final Map<String, String> DAYS =
      Map.of("weekday", "평일", "saturday", "토요일", "holiday", "휴일");
  private static final Map<String, String> BANDS =
      Map.of("early", "새벽", "morning", "아침", "day", "낮", "evening", "저녁", "night", "밤");
  private final ServerState server;
  private final FeedReport feeds;
  private final FeedAccess access;
  private final Timetables timetables;
  private final Recordings recordings;
  private final Accounts accounts;
  private final List<Tally> tallies;
  private final Clock clock;

  DeskController(
      ServerState server,
      FeedReport feeds,
      FeedAccess access,
      Timetables timetables,
      Recordings recordings,
      Accounts accounts,
      List<Tally> tallies,
      Clock clock) {
    this.server = server;
    this.feeds = feeds;
    this.access = access;
    this.timetables = timetables;
    this.recordings = recordings;
    this.accounts = accounts;
    this.tallies = tallies.stream().sorted(Comparator.comparingInt(Tally::order)).toList();
    this.clock = clock;
  }

  record Row(String label, Tally.Counts counts, @Nullable String link) {}

  record Hour(int hour, List<Departure> departures) {}

  record SurveyHour(int hour, List<Surveyed> departures) {}

  static final class Labels {
    private final Instant now;

    Labels(Instant now) {
      this.now = now;
    }

    public String time(@Nullable Instant time) {
      return time == null ? "" : TIME.format(time);
    }

    public String ago(@Nullable Instant time) {
      if (time == null) return "기록 없음";
      var passed = Duration.between(time, now);
      return passed.toMinutes() < 1 ? "방금" : length(passed) + " 전";
    }

    public String size(long bytes) {
      return bytes < 1_000_000
          ? Math.max(1, bytes / 1000) + "KB"
          : "%.1fMB".formatted(bytes / 1_000_000.0);
    }

    public String usage(ServerState.@Nullable Usage usage) {
      if (usage == null) return "읽지 못함";
      return "%d%% · %.1f / %.1fGB"
          .formatted(usage.percent(), usage.usedMb() / 1024.0, usage.totalMb() / 1024.0);
    }

    public String length(Duration duration) {
      long minutes = Math.max(0, duration.toMinutes());
      if (minutes < 60) return minutes + "분";
      return minutes < 48 * 60 ? minutes / 60 + "시간" : minutes / (24 * 60) + "일";
    }

    public String kind(FeedReport.Kind kind) {
      return kind == FeedReport.Kind.TRAINS ? "열차 위치" : "운행 안내";
    }

    public String day(String day) {
      return DAYS.getOrDefault(day, day);
    }

    public String band(Timetables.Band band, int days, int needed) {
      String when = BANDS.getOrDefault(band.id(), band.id());
      return switch (band.state()) {
        case "times" -> when + " 시각표";
        case "frequent" -> when + " 1시간에 " + band.perHour() + "대 이상";
        default -> when + " 모으는 중 " + Math.min(days, needed) + "/" + needed + "일";
      };
    }

    public String clock(int minute) {
      return "%02d:%02d".formatted(minute / 60 % 24, minute % 60);
    }

    public List<SurveyHour> surveyHours(List<Surveyed> departures) {
      var hours = new TreeMap<Integer, List<Surveyed>>();
      for (var d : departures) hours.computeIfAbsent(d.shown() / 60, k -> new ArrayList<>()).add(d);
      return hours.entrySet().stream()
          .map(
              e ->
                  new SurveyHour(
                      e.getKey() % 24,
                      e.getValue().stream()
                          .sorted(Comparator.comparingInt(Surveyed::shown))
                          .toList()))
          .toList();
    }

    public List<Hour> hours(List<Departure> departures) {
      var hours = new TreeMap<Integer, List<Departure>>();
      for (var d : departures)
        hours.computeIfAbsent(d.minute() / 60, k -> new ArrayList<>()).add(d);
      return hours.entrySet().stream()
          .map(
              e ->
                  new Hour(
                      e.getKey() % 24,
                      e.getValue().stream()
                          .sorted(Comparator.comparingInt(Departure::minute))
                          .toList()))
          .toList();
    }
  }

  @GetMapping("/admin/stats")
  String stats(Model model) {
    var now = clock.instant();
    var labels = new Labels(now);
    var date = now.atZone(TOKYO).toLocalDate();
    var today = date.atStartOfDay(TOKYO).toInstant();
    var week = date.minusDays(6).atStartOfDay(TOKYO).toInstant();
    var state = server.read();
    var reports = feeds.feeds();
    model.addAttribute("labels", labels);
    model.addAttribute("server", state);
    model.addAttribute("feeds", reports);
    model.addAttribute("access", access.count());
    model.addAttribute("problems", problems(state, reports, labels, now));
    model.addAttribute(
        "rows",
        tallies.stream()
            .map(t -> new Row(t.label(), t.source().count(today, week), LINKS.get(t.order())))
            .toList());
    var days = accounts.signups(14);
    model.addAttribute("days", days);
    model.addAttribute(
        "most", Math.max(1, days.stream().mapToLong(Accounts.Day::count).max().orElse(1)));
    return "admin/stats";
  }

  private static List<String> problems(
      ServerState.Snapshot state, List<FeedReport.Feed> feeds, Labels labels, Instant now) {
    var problems = new ArrayList<String>();
    if (state.memory() != null && state.memory().percent() >= 90)
      problems.add("메모리를 " + state.memory().percent() + "% 쓰고 있습니다.");
    if (state.disk() != null && state.disk().percent() >= 85)
      problems.add("디스크를 " + state.disk().percent() + "% 쓰고 있습니다.");
    if (state.hour().faults() > 0)
      problems.add("이번 시간에 서버 오류가 " + state.hour().faults() + "건 났습니다.");
    if (state.backup() != null && state.backup().plus(BACKUP_DUE).isBefore(now))
      problems.add("마지막 백업: " + labels.ago(state.backup()));
    for (var feed : feeds)
      if (feed.failing())
        problems.add(
            feed.owner()
                + " "
                + labels.kind(feed.kind())
                + "를 받지 못했습니다. 마지막으로 받은 때: "
                + labels.ago(feed.succeededAt()));
    return problems;
  }

  @GetMapping("/admin/timetables")
  String timetables(
      @RequestParam(required = false) String line,
      @RequestParam(required = false) String station,
      Model model) {
    model.addAttribute("labels", new Labels(clock.instant()));
    model.addAttribute("needed", timetables.neededDays());
    var lines = timetables.lines();
    model.addAttribute("lines", lines);
    var chosen = lines.stream().filter(l -> l.id().equals(line)).findFirst().orElse(null);
    model.addAttribute("line", chosen);
    if (chosen != null) model.addAttribute("number", AdminTimetables.number(chosen.id()));
    if (chosen == null) return "admin/timetables";
    var stops = timetables.stops(chosen.id());
    var stop = stops.stream().filter(s -> s.id().equals(station)).findFirst().orElse(null);
    model.addAttribute("stops", stops);
    model.addAttribute("stop", stop);
    if (stop != null)
      model.addAttribute("directions", timetables.directions(chosen.id(), stop.id()));
    return "admin/timetables";
  }

  @GetMapping("/admin/recordings")
  String recordings(Model model) {
    model.addAttribute("labels", new Labels(clock.instant()));
    model.addAttribute("items", recordings.recent());
    return "admin/recordings";
  }

  @GetMapping("/admin/recordings/{name}")
  ResponseEntity<Void> recording(@PathVariable String name) {
    return recordings
        .download(name)
        .map(url -> ResponseEntity.status(303).location(url).<Void>build())
        .orElseGet(() -> ResponseEntity.notFound().build());
  }

  @ExceptionHandler(com.haroya.road.common.ApiException.class)
  ResponseEntity<Void> storage() {
    return ResponseEntity.status(503).build();
  }

  @ExceptionHandler({
    org.springframework.dao.DataAccessException.class,
    org.springframework.transaction.TransactionException.class
  })
  ResponseEntity<Void> unavailable() {
    return ResponseEntity.internalServerError().build();
  }
}
