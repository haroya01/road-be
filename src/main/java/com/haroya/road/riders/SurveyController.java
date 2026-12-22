package com.haroya.road.riders;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.riders.Pieces.Grade;
import com.haroya.road.riders.Surveys.Left;
import com.haroya.road.riders.Surveys.Ride;
import com.haroya.road.riders.Surveys.Stop;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SurveyController {
  private static final int START = 3 * 60, END = 27 * 60, SAME_TRAIN_MINUTES = 3;
  private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
  private final Surveys surveys;
  private final Lines lines;
  private final Clock clock;

  SurveyController(Surveys surveys, Lines lines, Clock clock) {
    this.surveys = surveys;
    this.lines = lines;
    this.clock = clock;
  }

  record StopRequest(String station, Integer arrived, Integer departed, Boolean stopped) {}

  record RideRequest(
      String line,
      String date,
      String day,
      String grade,
      String gradeBasis,
      List<StopRequest> stops) {}

  record Departure(int minute, int days, String grade, String lastSeen) {}

  record Direction(String toward, String day, List<Departure> departures) {}

  @PutMapping("/api/me/surveys/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void put(CurrentDevice device, @PathVariable UUID id, @RequestBody RideRequest request) {
    if (!surveys.put(device.id(), id, ride(request))) throw refused();
  }

  @DeleteMapping("/api/me/surveys/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void delete(CurrentDevice device, @PathVariable UUID id) {
    if (!surveys.delete(device.id(), id)) throw refused();
  }

  private Ride ride(RideRequest request) {
    if (request.line == null
        || request.stops == null
        || request.stops.size() < 2
        || request.stops.size() > 200) throw bad();
    var stops = new ArrayList<Stop>();
    int last = START;
    for (var stop : request.stops) {
      if (stop == null
          || stop.station == null
          || !lines.serves(request.line, stop.station)
          || (!stops.isEmpty() && stops.getLast().station().equals(stop.station))
          || (Boolean.FALSE.equals(stop.stopped)
              && (stop.arrived != null || stop.departed != null))) throw bad();
      for (var minute : new Integer[] {stop.arrived, stop.departed}) {
        if (minute == null) continue;
        if (minute < last || minute >= END) throw bad();
        last = minute;
      }
      stops.add(new Stop(stop.station, stop.arrived, stop.departed, stop.stopped));
    }
    Grade grade;
    String day;
    try {
      grade = ObservedController.grade(request.grade, request.gradeBasis);
      day = request.day == null ? null : ObservedController.kind(request.day);
    } catch (ApiException e) {
      throw bad();
    }
    return new Ride(
        request.line, date(request.date), day, grade.name(), grade.basis(), List.copyOf(stops));
  }

  private LocalDate date(String value) {
    try {
      var date = LocalDate.parse(value == null ? "" : value);
      var today = LocalDate.ofInstant(clock.instant(), TOKYO);
      if (date.isAfter(today) || date.isBefore(today.minusDays(400))) throw bad();
      return date;
    } catch (DateTimeParseException e) {
      throw bad();
    }
  }

  static List<Direction> directions(List<Left> seen) {
    var directions = new ArrayList<Direction>();
    for (int from = 0, to; from < seen.size(); from = to) {
      var first = seen.get(from);
      to = from + 1;
      while (to < seen.size()
          && seen.get(to).toward().equals(first.toward())
          && seen.get(to).dayKind().equals(first.dayKind())) to++;
      directions.add(
          new Direction(first.toward(), first.dayKind(), departures(seen.subList(from, to))));
    }
    return List.copyOf(directions);
  }

  private static List<Departure> departures(List<Left> seen) {
    var trains = new ArrayList<List<Left>>();
    for (var next : seen) {
      var train =
          trains.stream()
              .filter(t -> next.minute() - t.getFirst().minute() <= SAME_TRAIN_MINUTES)
              .filter(t -> t.stream().noneMatch(s -> s.day().equals(next.day())))
              .filter(
                  t ->
                      t.stream()
                          .allMatch(
                              s ->
                                  s.grade().isEmpty()
                                      || next.grade().isEmpty()
                                      || s.grade().equals(next.grade())))
              .findFirst();
      if (train.isPresent()) train.get().add(next);
      else trains.add(new ArrayList<>(List.of(next)));
    }
    return trains.stream()
        .map(
            t ->
                new Departure(
                    t.getFirst().minute(),
                    t.size(),
                    t.stream().map(Left::grade).filter(g -> !g.isEmpty()).findFirst().orElse(null),
                    YearMonth.from(
                            t.stream().map(Left::day).max(LocalDate::compareTo).orElseThrow())
                        .toString()))
        .toList();
  }

  private static ApiException bad() {
    return ApiException.badRequest("survey");
  }

  private static ApiException refused() {
    return new ApiException(HttpStatus.FORBIDDEN, "surveyor");
  }
}
