package com.haroya.road.odpt;

import com.haroya.road.common.ApiException;
import com.haroya.road.odpt.StationData.Timetable;
import com.haroya.road.odpt.TrainLinks.Call;
import com.haroya.road.odpt.TrainLinks.Train;
import com.haroya.road.odpt.api.TrainRuns;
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
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
class RunningTrains implements TrainRuns {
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
  private static final Set<String> TIMED =
      Stream.concat(OPERATORS.stream(), Stream.of("JR-East", "Keio", "Tobu"))
          .collect(Collectors.toUnmodifiableSet());
  private static final int BEFORE_FIRST = 300;
  private static final int AHEAD = 1200;
  private static final int CHOICES = 5400;
  private static final int LATEST = 1800;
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

  record Choice(
      String line,
      LocalDate serviceDay,
      boolean estimated,
      @Nullable Source source,
      Instant asOf,
      Instant validUntil,
      List<Boardings.Boarding> trains) {}

  record Section(String line, @Nullable String trainType, List<TrainLinks.Leg> legs) {}

  record Course(
      long id,
      LocalDate serviceDay,
      boolean estimated,
      @Nullable Source source,
      @Nullable String destination,
      List<Section> sections) {}

  private record Table(@Nullable Source source, List<Train> trains) {
    private static final Table NONE = new Table(null, List.of());
  }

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
            .filter(op -> TIMED.contains(op.id()))
            .mapToInt(op -> op.lines().size())
            .sum();
    linked = new FeedCache<>(clock, served);
  }

  Running running(String line) {
    return running(line, OPERATORS, RunningTrains::near);
  }

  Running runs(String line) {
    return running(line, TIMED, RunningTrains::late);
  }

  private Running running(
      String line, Set<String> among, BiFunction<List<Train>, Integer, List<Train>> chosen) {
    var operator = operator(line);
    Instant now = clock.instant();
    var day = ServiceDay.at(now);
    var table = table(line, day, now, among);
    var trains = chosen.apply(table.trains(), day.second(now));
    var validUntil = validUntil(operator, now);
    return new Running(
        line,
        day.date(),
        true,
        table.source(),
        now.truncatedTo(ChronoUnit.SECONDS),
        validUntil.truncatedTo(ChronoUnit.SECONDS),
        trains);
  }

  Choice boarding(String line, String from, String to) {
    var operator = operator(line);
    Instant now = clock.instant();
    var day = ServiceDay.at(now);
    var table = table(line, day, now);
    int second = day.second(now);
    return new Choice(
        line,
        day.date(),
        true,
        table.source(),
        now.truncatedTo(ChronoUnit.SECONDS),
        validUntil(operator, now).truncatedTo(ChronoUnit.SECONDS),
        new Boardings(TrainRoute.paths(line), table.trains())
            .next(from, to, second, second + CHOICES));
  }

  private Instant validUntil(Operator operator, Instant now) {
    var until = now.plus(LIFETIME);
    return operator.challenge() && now.isBefore(end) ? FeedTime.earlier(end, until) : until;
  }

  Course course(String line, long id) {
    Instant now = clock.instant();
    var day = ServiceDay.at(now);
    operator(line);
    var table = table(line, day, now);
    var train =
        table.trains().stream()
            .filter(t -> t.id() == id && !near(List.of(t), day.second(now)).isEmpty())
            .findFirst()
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not_found"));
    var parts = parts(line, train, day, now);
    return new Course(
        id,
        day.date(),
        true,
        table.source(),
        train.destination(),
        parts.stream()
            .map(p -> new Section(p.line(), p.train().trainType(), p.train().legs()))
            .toList());
  }

  @Override
  public Optional<Run> find(String line, long id) {
    if (!lines.contains(line)) return Optional.empty();
    Instant now = clock.instant();
    var day = ServiceDay.at(now);
    return late(table(line, day, now).trains(), day.second(now)).stream()
        .filter(train -> train.id() == id)
        .findFirst()
        .flatMap(train -> run(parts(line, train, day, now), day, now));
  }

  private Optional<Run> run(List<ThroughTrain.Part> found, ServiceDay day, Instant now) {
    var parts = new ArrayList<Part>();
    var until = Instant.MAX;
    for (var part : found) {
      var source = table(part.line(), day, now).source();
      if (source == null) return Optional.empty();
      if (operator(part.line()).challenge()) until = end;
      var train = part.train();
      parts.add(
          new Part(
              part.line(),
              train.id(),
              train.trainType(),
              train.destination(),
              source.credit(),
              source.fetchedAt(),
              train.legs().stream()
                  .map(l -> new Leg(l.from(), l.to(), l.depart(), l.arrive(), l.leave()))
                  .toList()));
    }
    return Optional.of(new Run(List.copyOf(parts), until));
  }

  private List<ThroughTrain.Part> parts(String line, Train train, ServiceDay day, Instant now) {
    return ThroughTrain.parts(
        new ThroughTrain.Part(line, train),
        station ->
            TrainRoute.lines(station).stream()
                .filter(lines::contains)
                .flatMap(
                    other ->
                        table(other, day, now).trains().stream()
                            .map(t -> new ThroughTrain.Part(other, t)))
                .toList());
  }

  private Operator operator(String line) {
    return operators.stream()
        .filter(op -> op.lines().contains(line))
        .findFirst()
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not_found"));
  }

  private Table table(String line, ServiceDay day, Instant now) {
    return table(line, day, now, OPERATORS);
  }

  private Table table(String line, ServiceDay day, Instant now, Set<String> among) {
    var operator = operator(line);
    if (!among.contains(operator.id()) || !allowed(operator)) return Table.NONE;
    var fetchedAt = fetchedAt(operator);
    var table =
        linked.get(new Key(line, day.separate(), fetchedAt), () -> load(operator, line, day, now));
    if (table.credit() == null || !allowed(operator)) return Table.NONE;
    return new Table(new Source(table.credit(), fetchedAt), table.trains());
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
    var trains = TrainLinks.all(lines.indexOf(line), line, directions);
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

  private static List<Train> late(List<Train> trains, int second) {
    return trains.stream()
        .filter(train -> train.legs().getFirst().depart() <= second + BEFORE_FIRST)
        .filter(train -> train.legs().getLast().leave() > second - LATEST)
        .toList();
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
