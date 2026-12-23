package com.haroya.road.odpt;

import com.haroya.road.common.ApiException;
import com.haroya.road.odpt.StationData.Timetable;
import com.haroya.road.odpt.TrainLinks.Call;
import com.haroya.road.odpt.TrainLinks.Train;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
class RunningTrains {
  private static final Set<String> OPERATORS =
      Set.of(
          "Odakyu",
          "Tokyu",
          "Seibu",
          "Sotetsu",
          "TokyoMetro",
          "MIR",
          "TWR",
          "TamaMonorail",
          "Yurikamome");
  private static final int BEFORE_FIRST = 300;
  private static final int AHEAD = 1200;
  private static final Duration LIFETIME = Duration.ofMinutes(5);

  record Source(String credit, @Nullable Instant fetchedAt) {}

  record Running(
      String line,
      LocalDate serviceDay,
      boolean estimated,
      @Nullable Source source,
      Instant asOf,
      Instant validUntil,
      List<Train> trains) {}

  private record Key(String line, String day, @Nullable Instant fetchedAt) {}

  private record Linked(@Nullable String credit, List<Train> trains) {}

  private final EntityManager em;
  private final ObjectMapper mapper;
  private final Clock clock;
  private final Instant end;
  private final List<Operator> operators;
  private final List<String> lines;
  private final FeedCache<Key, Linked> linked;

  RunningTrains(EntityManager em, ObjectMapper mapper, Clock clock, FeedPolicy policy)
      throws IOException {
    this.em = em;
    this.mapper = mapper;
    this.clock = clock;
    end = policy.stationEnd();
    operators = Operator.select(mapper, "", null);
    lines = operators.stream().flatMap(op -> op.lines().stream()).sorted().toList();
    int served =
        operators.stream()
            .filter(op -> OPERATORS.contains(op.id()))
            .mapToInt(op -> op.lines().size())
            .sum();
    linked = new FeedCache<>(clock, served);
  }

  Running running(String line) {
    var operator =
        operators.stream()
            .filter(op -> op.lines().contains(line))
            .findFirst()
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not_found"));
    Instant now = clock.instant();
    var day = ServiceDay.at(now);
    Source source = null;
    var trains = List.<Train>of();
    if (OPERATORS.contains(operator.id()) && allowed(operator)) {
      var fetchedAt = fetchedAt(operator);
      var table =
          linked.get(
              new Key(line, day.separate(), fetchedAt), () -> load(operator, line, day, now));
      if (table.credit() != null && allowed(operator)) {
        source = new Source(table.credit(), fetchedAt);
        trains = near(table.trains(), day.second(now));
      }
    }
    var validUntil = now.plus(LIFETIME);
    if (operator.challenge() && now.isBefore(end)) validUntil = FeedTime.earlier(end, validUntil);
    return new Running(
        line,
        day.date(),
        true,
        source,
        now.truncatedTo(ChronoUnit.SECONDS),
        validUntil.truncatedTo(ChronoUnit.SECONDS),
        trains);
  }

  private boolean allowed(Operator operator) {
    return !operator.challenge() || clock.instant().isBefore(end);
  }

  private Instant fetchedAt(Operator operator) {
    return em.createQuery(
            "select timetablesFetchedAt from StationRun where operatorId=:id", Instant.class)
        .setParameter("id", operator.id())
        .getSingleResultOrNull();
  }

  private FeedCache.Entry<Linked> load(
      Operator operator, String line, ServiceDay day, Instant now) {
    String credit = null;
    var directions = new HashMap<String, Map<String, List<Call>>>();
    for (String railway : operator.railways().keySet().stream().sorted().toList()) {
      if (!operator.railways().get(railway).contains(line)) continue;
      for (var row : tables(em, operator, railway, day)) {
        var table = mapper.readValue((String) row[1], Timetable.class);
        if (!line.equals(table.line())) continue;
        credit = table.source().credit();
        directions
            .computeIfAbsent(table.direction(), k -> new HashMap<>())
            .computeIfAbsent((String) row[0], k -> new ArrayList<>())
            .addAll(calls(table));
      }
    }
    var trains =
        new TrainLinks(lines.indexOf(line), line, TrainRoute.path(line)).trains(directions);
    var until = day.date().plusDays(1).atTime(3, 0).atZone(ServiceDay.TOKYO).toInstant();
    return new FeedCache.Entry<>(new Linked(credit, trains), credit == null ? now : until);
  }

  static List<Object[]> tables(
      EntityManager em, Operator operator, String railway, ServiceDay day) {
    return em.createQuery(
            "select stationId, payload from StationData where code like :code and serviceDay in (:day,:separate) order by code",
            Object[].class)
        .setParameter("code", "odpt.StationTimetable:" + operator.id() + "." + railway + ".%")
        .setParameter("day", day.calendar())
        .setParameter("separate", day.separate())
        .getResultList();
  }

  static List<Call> calls(Timetable table) {
    var origins = Set.copyOf(Objects.requireNonNullElse(table.origins(), List.of()));
    var calls = new ArrayList<Call>();
    for (int i = 0; i < table.departures().size(); i++) {
      var departure = table.departures().get(i);
      calls.add(
          new Call(
              departure.minute(),
              departure.trainType() == null ? null : departure.trainType().intern(),
              departure.destinations().isEmpty() ? null : departure.destinations().getFirst(),
              table.numbers() == null ? null : table.numbers().get(i),
              origins.contains(i)));
    }
    return calls;
  }

  private static List<Train> near(List<Train> trains, int second) {
    var near = new ArrayList<Train>();
    for (var train : trains) {
      if (train.legs().getFirst().depart() > second + BEFORE_FIRST) continue;
      var legs =
          train.legs().stream()
              .filter(leg -> leg.leave() > second)
              .filter(leg -> leg.depart() <= second + AHEAD)
              .toList();
      if (!legs.isEmpty())
        near.add(
            new Train(
                train.id(),
                legs.getFirst().trainType(),
                train.destination(),
                legs,
                train.first(),
                train.last()));
    }
    return near;
  }
}
