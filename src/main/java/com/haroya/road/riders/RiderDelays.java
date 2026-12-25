package com.haroya.road.riders;

import com.haroya.road.common.ApiException;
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

// Readings stay in memory only. How many there are and when they came could name a rider, so
// neither is told.
@RestController
class RiderDelays {
  static final Duration KEPT = Duration.ofMinutes(15);
  static final Duration LATEST = Duration.ofMinutes(5);
  static final int LATE = 3;
  static final int LONGEST = 30;
  static final int HELD = 50;
  private final ConcurrentHashMap<Way, Deque<Reading>> ways = new ConcurrentHashMap<>();
  private final Tickets tickets;
  private final Lines lines;
  private final Clock clock;

  RiderDelays(Tickets tickets, Lines lines, Clock clock) {
    this.tickets = tickets;
    this.lines = lines;
    this.clock = clock;
  }

  private record Way(String line, String toward) {}

  private record Reading(Instant at, int minutes) {}

  record DelayRequest(String line, String toward, Integer minutes) {}

  record Delay(String line, String toward, int minutes) {}

  record Delays(List<Delay> delays) {}

  @PostMapping("/api/observed/delays")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void tell(
      @RequestHeader(name = ObservedController.TICKET, required = false) String ticket,
      @RequestBody DelayRequest request) {
    if (request.line == null
        || request.toward == null
        || !lines.serves(request.line, request.toward)
        || request.minutes == null
        || request.minutes != 0 && (request.minutes < LATE || request.minutes > LONGEST))
      throw ApiException.badRequest("observed_piece");
    tickets.spendOnce(ticket);
    var reading = new Reading(clock.instant(), request.minutes);
    ways.compute(
        new Way(request.line, request.toward),
        (way, held) -> {
          var readings = held == null ? new ArrayDeque<Reading>() : held;
          readings.addLast(reading);
          if (readings.size() > HELD) readings.removeFirst();
          return readings;
        });
  }

  @GetMapping("/api/lines/rider-delays")
  ResponseEntity<Delays> shown() {
    var oldest = clock.instant().minus(KEPT);
    var delays =
        List.copyOf(ways.keySet()).stream()
            .map(way -> shown(way, oldest))
            .filter(Objects::nonNull)
            .sorted(Comparator.comparing(Delay::line).thenComparing(Delay::toward))
            .toList();
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Delays(delays));
  }

  private Delay shown(Way way, Instant oldest) {
    var told = new Delay[1];
    ways.computeIfPresent(
        way,
        (key, readings) -> {
          readings.removeIf(reading -> !reading.at.isAfter(oldest));
          if (readings.isEmpty()) return null;
          var since = readings.getLast().at.minus(LATEST);
          var minutes =
              readings.stream()
                  .filter(reading -> reading.at.isAfter(since))
                  .mapToInt(Reading::minutes)
                  .sorted()
                  .toArray();
          int middle = minutes[(minutes.length - 1) / 2];
          if (middle >= LATE) told[0] = new Delay(key.line, key.toward, middle);
          return readings;
        });
    return told[0];
  }

  void forget() {
    var oldest = clock.instant().minus(KEPT);
    List.copyOf(ways.keySet()).forEach(way -> shown(way, oldest));
  }

  void clear() {
    ways.clear();
  }
}
