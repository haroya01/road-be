package com.haroya.road.riders;

import com.haroya.road.common.ApiException;
import com.haroya.road.find.api.AppProof;
import com.haroya.road.riders.Pieces.Grade;
import com.haroya.road.riders.Pieces.Run;
import com.haroya.road.riders.Pieces.Time;
import com.haroya.road.riders.Pieces.Took;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ObservedController {
  static final String TICKET = "X-Observed-Ticket";
  private static final Set<String> KINDS = Set.of("weekday", "saturday", "holiday");
  private static final DateTimeFormatter MINUTE =
      DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mmXXX");
  private static final int ENOUGH_RUNS = 10;
  private static final int ACCEPTED_DAYS = 5;
  private final SigningKeys keys;
  private final Tickets tickets;
  private final Pieces pieces;
  private final Folds folds;
  private final Lines lines;
  private final OpenTimetables opened;
  private final Clock clock;

  ObservedController(
      SigningKeys keys,
      Tickets tickets,
      Pieces pieces,
      Folds folds,
      Lines lines,
      OpenTimetables opened,
      Clock clock) {
    this.opened = opened;
    this.keys = keys;
    this.tickets = tickets;
    this.pieces = pieces;
    this.folds = folds;
    this.lines = lines;
    this.clock = clock;
  }

  record Key(
      String id, String spki, LocalDate signsFrom, LocalDate signsUntil, LocalDate acceptsUntil) {}

  record Keys(List<Key> keys) {}

  record BlindRequest(
      String keyId, String payload, String assertion, String key, List<String> blinded) {}

  record Signed(String key, List<String> signatures) {}

  record TimeRequest(
      String line,
      String station,
      String toward,
      String departed,
      String day,
      String grade,
      String gradeBasis) {}

  record RunRequest(
      String line,
      String from,
      String to,
      Integer seconds,
      Boolean fromStop,
      Boolean toStop,
      String day,
      String band,
      String grade,
      String gradeBasis) {}

  record Direction(String toward, String day, Merge.Table table) {}

  record Timetable(
      String line,
      String station,
      int neededDays,
      List<Direction> directions,
      List<SurveyTable.Direction> surveyed) {}

  record Hop(
      String from,
      String to,
      boolean fromStop,
      boolean toStop,
      String day,
      String band,
      int seconds,
      long seen) {}

  record Hops(String line, List<Hop> hops) {}

  @GetMapping("/api/observed/keys")
  ResponseEntity<Keys> keys() {
    return shared(
        new Keys(
            keys.accepting(tickets.today()).stream()
                .map(
                    k ->
                        new Key(
                            k.id(),
                            Base64.getEncoder().encodeToString(k.spki()),
                            k.signsFrom(),
                            k.signsUntil(),
                            k.acceptsUntil()))
                .toList()));
  }

  @PostMapping("/api/observed/tickets")
  ResponseEntity<Signed> issue(@RequestBody BlindRequest request) {
    if (request.key == null
        || request.blinded == null
        || request.blinded.isEmpty()
        || request.blinded.size() > Tickets.PER_REQUEST) throw Tickets.malformed();
    var blinded = request.blinded.stream().map(ObservedController::blinded).toList();
    var key =
        tickets.approve(
            new AppProof.Request(request.keyId, request.payload, request.assertion),
            request.key,
            blinded);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(
            new Signed(
                request.key,
                blinded.stream()
                    .map(b -> Base64.getEncoder().encodeToString(BlindRsa.sign(key, b)))
                    .toList()));
  }

  private static byte[] blinded(String value) {
    try {
      byte[] decoded = Base64.getDecoder().decode(value == null ? "" : value);
      if (decoded.length == BlindRsa.BYTES
          && Base64.getEncoder().encodeToString(decoded).equals(value)) return decoded;
    } catch (IllegalArgumentException e) {
      throw Tickets.malformed();
    }
    throw Tickets.malformed();
  }

  @PostMapping("/api/observed/times")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void time(
      @RequestHeader(name = TICKET, required = false) String ticket,
      @RequestBody TimeRequest request) {
    if (request.line == null
        || request.station == null
        || request.toward == null
        || !lines.joins(request.line, request.station, request.toward)) throw bad();
    var left = departed(request.departed);
    int minute = left.getHour() * 60 + left.getMinute();
    LocalDate day = left.toLocalDate();
    if (left.getHour() < 3) {
      day = day.minusDays(1);
      minute += 24 * 60;
    }
    pieces.add(
        ticket,
        new Time(
            request.line,
            request.station,
            request.toward,
            kind(request.day),
            day,
            minute,
            grade(request.grade, request.gradeBasis)));
  }

  @PostMapping("/api/observed/runs")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void run(
      @RequestHeader(name = TICKET, required = false) String ticket,
      @RequestBody RunRequest request) {
    if (request.line == null
        || request.from == null
        || request.to == null
        || !lines.joins(request.line, request.from, request.to)
        || request.seconds == null
        || request.seconds < 10
        || request.seconds > 7200
        || request.seconds % 10 != 0
        || request.fromStop == null
        || request.toStop == null
        || request.band == null
        || !RideBand.known(request.band)) throw bad();
    pieces.add(
        ticket,
        new Run(
            request.line,
            request.from,
            request.to,
            request.fromStop,
            request.toStop,
            kind(request.day),
            request.band,
            request.seconds,
            grade(request.grade, request.gradeBasis)));
  }

  @GetMapping("/api/observed/timetables")
  ResponseEntity<Timetable> timetable(@RequestParam String line, @RequestParam String station) {
    if (!lines.serves(line, station)) throw bad();
    var order = Comparator.comparing(Folds.Side::toward).thenComparing(Folds.Side::dayKind);
    var directions =
        folds.tables(line, station, order).entrySet().stream()
            .map(e -> new Direction(e.getKey().toward(), e.getKey().dayKind(), e.getValue()))
            .toList();
    return shared(
        new Timetable(line, station, Merge.DAYS, directions, opened.shown(line, station)));
  }

  @GetMapping("/api/observed/runs")
  ResponseEntity<Hops> hops(@RequestParam String line) {
    var groups = new java.util.LinkedHashMap<Hop, List<Took>>();
    for (var took : pieces.runs(line))
      groups
          .computeIfAbsent(
              new Hop(
                  took.from(),
                  took.to(),
                  took.fromStop(),
                  took.toStop(),
                  took.dayKind(),
                  took.band(),
                  0,
                  0),
              k -> new ArrayList<>())
          .add(took);
    var hops = new ArrayList<Hop>();
    groups.forEach(
        (key, values) -> {
          long total = values.stream().mapToLong(Took::seen).sum();
          if (total < ENOUGH_RUNS) return;
          long passed = 0;
          for (var took : values) {
            passed += took.seen();
            if (passed * 2 >= total) {
              hops.add(
                  new Hop(
                      key.from,
                      key.to,
                      key.fromStop,
                      key.toStop,
                      key.day,
                      key.band,
                      took.seconds(),
                      total));
              return;
            }
          }
        });
    return shared(new Hops(line, List.copyOf(hops)));
  }

  private LocalDateTime departed(String value) {
    try {
      var at = OffsetDateTime.parse(value == null ? "" : value, MINUTE);
      var now = clock.instant();
      if (!at.getOffset().equals(ZoneOffset.ofHours(9))
          || at.toInstant().isAfter(now.plus(1, ChronoUnit.MINUTES))
          || at.toInstant().isBefore(now.minus(ACCEPTED_DAYS, ChronoUnit.DAYS))) throw bad();
      return at.toLocalDateTime();
    } catch (DateTimeParseException e) {
      throw bad();
    }
  }

  static String kind(String day) {
    if (day == null || !KINDS.contains(day)) throw bad();
    return day;
  }

  static Grade grade(String name, String basis) {
    if (name == null && basis == null) return new Grade("", "");
    if (name == null
        || basis == null
        || !(basis.equals("rider") || basis.equals("pattern"))
        || name.isEmpty()
        || !name.equals(name.strip())
        || name.codePointCount(0, name.length()) > 32
        || name.codePoints().anyMatch(Character::isISOControl)) throw bad();
    return new Grade(name, basis);
  }

  private static <T> ResponseEntity<T> shared(T body) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.maxAge(Duration.ofMinutes(10)).cachePublic())
        .body(body);
  }

  private static ApiException bad() {
    return ApiException.badRequest("observed_piece");
  }
}
