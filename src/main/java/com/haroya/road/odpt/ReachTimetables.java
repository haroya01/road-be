package com.haroya.road.odpt;

import com.haroya.road.odpt.StationData.Timetable;
import com.haroya.road.odpt.TrainLinks.Call;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
class ReachTimetables {
  // JR東日本の時刻表は利用条件の確認が取れるまで入れない
  static final Set<String> OPERATORS =
      Set.of(
          "TokyoMetro",
          "YokohamaMunicipal",
          "TWR",
          "MIR",
          "TamaMonorail",
          "Yurikamome",
          "Odakyu",
          "Keio",
          "Tobu",
          "Keikyu",
          "Seibu",
          "Sotetsu",
          "Tokyu");

  record Key(String day, @Nullable String version, Map<String, Instant> fetched) {}

  private final EntityManager em;
  private final ObjectMapper mapper;
  private final Clock clock;
  private final Instant end;
  private final Path directory;
  private final List<Operator> operators;
  private final List<String> lines;
  private final FeedCache<Key, ReachNetwork> networks;

  ReachTimetables(
      EntityManager em,
      ObjectMapper mapper,
      Clock clock,
      FeedPolicy policy,
      @Value("${road.timetable.directory:${java.io.tmpdir}/road-timetables}") Path directory)
      throws IOException {
    this.em = em;
    this.mapper = mapper;
    this.clock = clock;
    this.directory = directory;
    end = policy.stationEnd();
    var all = Operator.select(mapper, "", null);
    operators = all.stream().filter(op -> OPERATORS.contains(op.id())).toList();
    lines = all.stream().flatMap(op -> op.lines().stream()).sorted().toList();
    networks = new FeedCache<>(clock, 1);
  }

  record Current(Key key, ReachNetwork network) {}

  Current at(ServiceDay day) {
    var key = new Key(day.date().toString(), version(), fetched());
    var until = day.date().plusDays(1).atTime(3, 0).atZone(ServiceDay.TOKYO).toInstant();
    return new Current(key, networks.get(key, () -> new FeedCache.Entry<>(load(key, day), until)));
  }

  private @Nullable String version() {
    try {
      String version =
          mapper
              .readTree(Files.readAllBytes(directory.resolve("current.json")))
              .path("version")
              .asString("");
      return version.matches("[0-9A-Za-z]{1,64}") && Files.isReadable(file(version))
          ? version
          : null;
    } catch (NoSuchFileException e) {
      return null;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private Path file(String version) {
    return directory.resolve(version + ".reach.gz");
  }

  private Map<String, Instant> fetched() {
    boolean active = clock.instant().isBefore(end);
    var fetched = new TreeMap<String, Instant>();
    for (var row :
        em.createQuery(
                "select operatorId, timetablesFetchedAt from StationRun where timetablesFetchedAt is not null and (challenge=false or :active=true)",
                Object[].class)
            .setParameter("active", active)
            .getResultList())
      if (OPERATORS.contains((String) row[0])) fetched.put((String) row[0], (Instant) row[1]);
    return fetched;
  }

  private ReachNetwork load(Key key, ServiceDay day) {
    var graph = new ReachGraph.Builder();
    var sources = new ArrayList<ReachNetwork.Source>();
    if (key.version() != null) {
      try {
        sources.addAll(ReachFile.read(file(key.version()), day.date(), graph));
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    var known = new HashSet<String>();
    sources.forEach(source -> known.addAll(source.lines()));
    var trains = new ReachTrains();
    for (var operator : operators) {
      var fetchedAt = key.fetched().get(operator.id());
      if (fetchedAt == null) continue;
      read(operator, day, fetchedAt, known, trains, sources);
    }
    trains.into(graph);
    return new ReachNetwork(graph.build(), List.copyOf(sources));
  }

  private void read(
      Operator operator,
      ServiceDay day,
      Instant fetchedAt,
      Set<String> known,
      ReachTrains trains,
      List<ReachNetwork.Source> sources) {
    var tables = new TreeMap<String, Map<String, Map<String, List<Call>>>>();
    String credit = null;
    for (String railway : operator.railways().keySet().stream().sorted().toList())
      for (var row : RunningTrains.tables(em, operator, railway, day)) {
        var table = mapper.readValue((String) row[1], Timetable.class);
        if (!operator.lines().contains(table.line()) || known.contains(table.line())) continue;
        credit = table.source().credit();
        tables
            .computeIfAbsent(table.line(), k -> new HashMap<>())
            .computeIfAbsent(table.direction(), k -> new HashMap<>())
            .computeIfAbsent((String) row[0], k -> new ArrayList<>())
            .addAll(RunningTrains.calls(table));
      }
    if (credit == null) return;
    var served = new HashSet<String>();
    tables.forEach(
        (line, directions) -> {
          var linked =
              new TrainLinks(lines.indexOf(line), line, TrainRoute.path(line)).trains(directions);
          if (linked.isEmpty()) return;
          trains.add(operator.id(), line, linked);
          served.add(line);
        });
    sources.add(new ReachNetwork.Source(credit, null, null, fetchedAt, served));
  }
}
