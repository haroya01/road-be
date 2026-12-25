package com.haroya.road.riders;

import com.haroya.road.common.ApiException;
import com.haroya.road.odpt.api.TrainRuns;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RiderDelays {
  static final Duration KEPT = Duration.ofMinutes(15);
  static final Duration LATEST = Duration.ofMinutes(5);
  static final int LATE = 3;
  static final int LONGEST = 30;
  static final int HELD = 50;
  private final ConcurrentHashMap<Long, Told> trains = new ConcurrentHashMap<>();
  private final Tickets tickets;
  private final TrainRuns runs;
  private final Clock clock;

  RiderDelays(Tickets tickets, TrainRuns runs, Clock clock) {
    this.tickets = tickets;
    this.runs = runs;
    this.clock = clock;
  }

  private record Reading(Instant at, int minutes) {}

  private record Told(TrainRuns.Run run, Deque<Reading> readings) {}

  record DelayRequest(String line, Long train, Integer minutes) {}

  record Delay(int minutes, List<TrainRuns.Part> parts) {}

  record Delays(List<Delay> delays) {}

  @PostMapping("/api/observed/delays")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void tell(
      @RequestHeader(name = ObservedController.TICKET, required = false) String ticket,
      @RequestBody DelayRequest request) {
    if (request.line == null
        || request.train == null
        || request.minutes == null
        || (request.minutes != 0 && (request.minutes < LATE || request.minutes > LONGEST)))
      throw ApiException.badRequest("observed_piece");
    var run =
        runs.find(request.line, request.train)
            .orElseThrow(() -> ApiException.badRequest("observed_piece"));
    tickets.spendOnce(ticket);
    var reading = new Reading(clock.instant(), request.minutes);
    trains.compute(
        run.parts().getFirst().train(),
        (train, held) -> {
          var readings = held == null ? new ArrayDeque<Reading>() : held.readings;
          readings.addLast(reading);
          if (readings.size() > HELD) readings.removeFirst();
          return new Told(run, readings);
        });
  }

  @GetMapping("/api/lines/rider-delays")
  ResponseEntity<Delays> shown() {
    var now = clock.instant();
    var delays =
        List.copyOf(trains.keySet()).stream()
            .map(train -> shown(train, now))
            .filter(Objects::nonNull)
            .sorted(Comparator.comparingLong(delay -> delay.parts.getFirst().train()))
            .toList();
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Delays(delays));
  }

  private Delay shown(Long train, Instant now) {
    var shown = new Delay[1];
    trains.computeIfPresent(
        train,
        (key, told) -> {
          var readings = told.readings;
          readings.removeIf(reading -> !reading.at.isAfter(now.minus(KEPT)));
          if (readings.isEmpty() || !told.run.until().isAfter(now)) return null;
          var since = readings.getLast().at.minus(LATEST);
          var minutes =
              readings.stream()
                  .filter(reading -> reading.at.isAfter(since))
                  .mapToInt(Reading::minutes)
                  .sorted()
                  .toArray();
          int middle = minutes[(minutes.length - 1) / 2];
          if (middle >= LATE) shown[0] = new Delay(middle, told.run.parts());
          return told;
        });
    return shown[0];
  }

  void forget() {
    var now = clock.instant();
    List.copyOf(trains.keySet()).forEach(train -> shown(train, now));
  }
}
