package com.haroya.road.riders;

import com.haroya.road.riders.OpenTimetables.Board;
import com.haroya.road.riders.SurveyTable.Departure;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
class OpenTimetableController {
  private static final Duration KEPT = Duration.ofMinutes(10);
  private static final Map<String, String> DAYS =
      Map.of("weekday", "平日", "saturday", "土曜", "holiday", "休日");
  private final OpenTimetables opened;
  private final Lines lines;

  OpenTimetableController(OpenTimetables opened, Lines lines) {
    this.opened = opened;
    this.lines = lines;
  }

  record OpenedLine(String id, String owner, String name, int stations, int departures) {}

  record Hour(String name, List<Departure> departures) {}

  record Way(String station, String toward, String day, List<Hour> hours) {}

  @GetMapping("/api/open/timetables")
  String page(
      @RequestParam(required = false) @Nullable String line,
      Model model,
      jakarta.servlet.http.HttpServletResponse response) {
    var boards = opened.boards();
    var found = new LinkedHashMap<String, List<Board>>();
    for (var board : boards)
      found.computeIfAbsent(board.place().line(), k -> new ArrayList<>()).add(board);
    model.addAttribute("lines", found.entrySet().stream().map(e -> line(e)).toList());
    var chosen = line == null ? null : found.get(line);
    model.addAttribute("chosen", chosen == null ? null : line(Map.entry(line, chosen)));
    model.addAttribute("ways", chosen == null ? List.of() : ways(chosen));
    response.setHeader(
        HttpHeaders.CACHE_CONTROL, CacheControl.maxAge(KEPT).cachePublic().getHeaderValue());
    return "open/timetables";
  }

  private OpenedLine line(Map.Entry<String, List<Board>> line) {
    return new OpenedLine(
        line.getKey(),
        lines.owner(line.getKey()),
        lines.name(line.getKey()),
        line.getValue().size(),
        line.getValue().stream()
            .flatMap(b -> b.directions().stream())
            .mapToInt(d -> d.departures().size())
            .sum());
  }

  private List<Way> ways(List<Board> boards) {
    var ways = new ArrayList<Way>();
    for (var board : boards)
      for (var direction : board.directions()) {
        var hours = new TreeMap<Integer, List<Departure>>();
        for (var departure : direction.departures())
          hours.computeIfAbsent(departure.minute() / 60, k -> new ArrayList<>()).add(departure);
        ways.add(
            new Way(
                lines.station(board.place().station()),
                lines.station(direction.toward()),
                DAYS.getOrDefault(direction.day(), direction.day()),
                hours.entrySet().stream()
                    .map(
                        e ->
                            new Hour(
                                (e.getKey() >= 24 ? "翌" : "") + e.getKey() % 24 + "時",
                                e.getValue()))
                    .toList()));
      }
    return ways;
  }

  @GetMapping("/api/open/timetables.csv")
  ResponseEntity<byte[]> file(@RequestParam(required = false) @Nullable String line) {
    var text =
        new StringBuilder(
            "operator,line,line_id,station,station_id,next_station,next_station_id,day,departure,type,observed_days\r\n");
    for (var board : opened.boards()) {
      var place = board.place();
      if (line != null && !line.equals(place.line())) continue;
      for (var direction : board.directions())
        for (var departure : direction.departures())
          row(
              text,
              lines.owner(place.line()),
              lines.name(place.line()),
              place.line(),
              lines.station(place.station()),
              place.station(),
              lines.station(direction.toward()),
              direction.toward(),
              direction.day(),
              "%02d:%02d".formatted(departure.minute() / 60, departure.minute() % 60),
              departure.grade() == null ? "" : departure.grade(),
              Integer.toString(departure.days()));
    }
    return ResponseEntity.ok()
        .cacheControl(CacheControl.maxAge(KEPT).cachePublic())
        .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment().filename("timetables.csv").build().toString())
        .body(text.toString().getBytes(StandardCharsets.UTF_8));
  }

  private static void row(StringBuilder text, String... values) {
    for (int i = 0; i < values.length; i++) {
      if (i > 0) text.append(',');
      var value = values[i];
      if (value.matches("(?s).*[\",\\r\\n].*")) value = '"' + value.replace("\"", "\"\"") + '"';
      text.append(value);
    }
    text.append("\r\n");
  }
}
