package com.haroya.road.riders;

import com.haroya.road.riders.OpenTimetables.Board;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
class OpenTimetableController {
  private static final Duration KEPT = Duration.ofMinutes(10);
  private static final Map<String, String> DAYS =
      Map.of("weekday", "平日", "saturday", "土曜", "holiday", "休日");
  private static final String OPERATOR = "operator", RIDERS = "riders";
  private final OpenTimetables opened;
  private final PublishedTimes published;
  private final Lines lines;

  OpenTimetableController(OpenTimetables opened, PublishedTimes published, Lines lines) {
    this.opened = opened;
    this.published = published;
    this.lines = lines;
  }

  record OpenedLine(String id, String owner, String name, int stations, long departures) {}

  record Departure(int minute, String grade) {}

  record Hour(String name, List<Departure> departures) {}

  record Way(String station, String toward, String day, boolean riders, List<Hour> hours) {}

  private record Side(String station, String toward, String day, String source) {}

  private record Time(Side side, int minute, String grade, int days) {}

  private static final class Total {
    final Set<String> stations = new HashSet<>();
    long departures;

    void add(String station, long count) {
      stations.add(station);
      departures += count;
    }
  }

  @GetMapping("/api/open/timetables")
  String page(
      @RequestParam(required = false) @Nullable String line,
      Model model,
      HttpServletResponse response) {
    var boards = opened.boards();
    var totals = new TreeMap<String, Total>();
    for (var board : boards)
      for (var direction : board.directions())
        totals
            .computeIfAbsent(board.place().line(), k -> new Total())
            .add(board.place().station(), direction.departures().size());
    for (var stop : published.stops())
      totals.computeIfAbsent(stop.line(), k -> new Total()).add(stop.station(), stop.departures());
    model.addAttribute(
        "lines", totals.entrySet().stream().map(e -> line(e.getKey(), e.getValue())).toList());
    var chosen = line == null ? null : totals.get(line);
    model.addAttribute("chosen", chosen == null ? null : line(line, chosen));
    model.addAttribute("ways", chosen == null ? List.of() : ways(times(line, boards)));
    response.setHeader(
        HttpHeaders.CACHE_CONTROL, CacheControl.maxAge(KEPT).cachePublic().getHeaderValue());
    return "open/timetables";
  }

  private OpenedLine line(String id, Total total) {
    return new OpenedLine(
        id, lines.owner(id), lines.name(id), total.stations.size(), total.departures);
  }

  private List<Time> times(String line, List<Board> boards) {
    var times = new ArrayList<Time>();
    for (var board : boards)
      if (board.place().line().equals(line))
        for (var direction : board.directions()) {
          var side =
              new Side(board.place().station(), direction.toward(), direction.day(), OPERATOR);
          for (var d : direction.departures())
            times.add(new Time(side, d.minute(), d.grade() == null ? "" : d.grade(), d.days()));
        }
    for (var t : published.times(line))
      times.add(
          new Time(
              new Side(t.station(), t.toward(), t.day(), RIDERS), t.minute(), t.grade(), t.days()));
    return times;
  }

  private List<Way> ways(List<Time> times) {
    var sides = new LinkedHashMap<Side, SortedMap<Integer, List<Departure>>>();
    for (var time : times)
      sides
          .computeIfAbsent(time.side, k -> new TreeMap<>())
          .computeIfAbsent(time.minute / 60, k -> new ArrayList<>())
          .add(new Departure(time.minute, time.grade));
    return sides.entrySet().stream().map(e -> way(e.getKey(), e.getValue())).toList();
  }

  private Way way(Side side, SortedMap<Integer, List<Departure>> hours) {
    return new Way(
        lines.station(side.station),
        lines.station(side.toward),
        DAYS.getOrDefault(side.day, side.day),
        side.source.equals(RIDERS),
        hours.entrySet().stream()
            .map(e -> new Hour((e.getKey() >= 24 ? "翌" : "") + e.getKey() % 24 + "時", e.getValue()))
            .toList());
  }

  @GetMapping("/api/open/timetables.csv")
  void file(@RequestParam(required = false) @Nullable String line, HttpServletResponse response)
      throws IOException {
    var boards = opened.boards();
    var open = new TreeSet<String>();
    boards.forEach(b -> open.add(b.place().line()));
    published.stops().forEach(s -> open.add(s.line()));
    if (line != null) open.retainAll(Set.of(line));
    response.setHeader(
        HttpHeaders.CACHE_CONTROL, CacheControl.maxAge(KEPT).cachePublic().getHeaderValue());
    response.setHeader(
        HttpHeaders.CONTENT_DISPOSITION,
        ContentDisposition.attachment().filename("timetables.csv").build().toString());
    response.setContentType("text/csv;charset=UTF-8");
    var out = response.getWriter();
    out.write(
        "operator,line,line_id,station,station_id,next_station,next_station_id,day,departure,type,observed_days,source\r\n");
    for (var id : open)
      for (var time : times(id, boards))
        row(
            out,
            lines.owner(id),
            lines.name(id),
            id,
            lines.station(time.side.station),
            time.side.station,
            lines.station(time.side.toward),
            time.side.toward,
            time.side.day,
            "%02d:%02d".formatted(time.minute / 60, time.minute % 60),
            time.grade,
            Integer.toString(time.days),
            time.side.source);
  }

  private static void row(PrintWriter out, String... values) {
    for (int i = 0; i < values.length; i++) {
      if (i > 0) out.append(',');
      var value = values[i];
      if (value.matches("(?s).*[\",\\r\\n].*")) value = '"' + value.replace("\"", "\"\"") + '"';
      out.append(value);
    }
    out.append("\r\n");
  }
}
