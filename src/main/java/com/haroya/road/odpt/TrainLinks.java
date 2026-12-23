package com.haroya.road.odpt;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.haroya.road.odpt.StationData.Destination;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.core.io.ClassPathResource;

record TrainLinks(int number, String line, List<String> path, int offset) {
  TrainLinks(int number, String line, List<String> path) {
    this(number, line, path, 0);
  }

  private static final long FIRST_ID = 1_000_000_000L;
  private static final int LINES = 1000;
  private static final int STATIONS = 128;
  private static final int DAY_START = 180;
  private static final int DAY = 1440;
  private static final int DWELL = 30;
  private static final int EARLY = 60;
  private static final int LATE = 420;
  private static final String NOWHERE = "-";
  private static final List<String[]> EXITS = exits();

  record Call(
      int minute, String trainType, Destination destination, String number, boolean origin) {}

  record Stop(int at, Call call) {}

  record Leg(
      String from, String to, int depart, int arrive, int leave, @JsonIgnore String trainType) {}

  record Train(
      long id,
      String trainType,
      String destination,
      List<Leg> legs,
      @JsonIgnore Call first,
      @JsonIgnore Call last) {}

  private record Service(String number, String trainType, String destination) {
    Service(Call call) {
      this(
          call.number(),
          call.number() == null ? call.trainType() : null,
          call.number() == null && call.destination() != null ? call.destination().code() : null);
    }
  }

  private record Hop(String from, String to) {}

  private record Pattern(String trainType, Hop hop) {}

  private record Way(boolean reversed, List<String> order, List<List<Stop>> runs) {}

  private static List<String[]> exits() {
    try {
      return new ClassPathResource("odpt-exits.tsv")
          .getContentAsString(StandardCharsets.UTF_8)
          .lines()
          .filter(s -> !s.startsWith("#"))
          .map(s -> s.split("\t", -1))
          .toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static List<Train> all(int number, String line, Map<String, Map<String, List<Call>>> directions) {
    var ring = TrainRoute.ring(line);
    if (!ring.isEmpty())
      return LoopLinks.all(FIRST_ID + number * 2L * STATIONS * DAY, ring, directions);
    var trains = new ArrayList<Train>();
    int offset = 0;
    for (var path : TrainRoute.paths(line)) {
      trains.addAll(new TrainLinks(number, line, path, offset).trains(directions));
      offset += path.size();
    }
    return TrainRoute.paths(line).size() < 2 ? List.copyOf(trains) : acrossPaths(trains);
  }

  private static List<Train> acrossPaths(List<Train> trains) {
    var starts = new ArrayList<>(trains);
    starts.removeIf(train -> train.first().origin() || train.first().number() == null);
    var next = new IdentityHashMap<Train, Train>();
    var followers = Collections.<Train>newSetFromMap(new IdentityHashMap<>());
    for (var train : trains)
      starts.stream()
          .filter(start -> start.first().number().equals(train.last().number()))
          .filter(start -> follows(train.legs().getLast(), start.legs().getFirst()))
          .filter(start -> !followers.contains(start))
          .findFirst()
          .ifPresent(
              start -> {
                next.put(train, start);
                followers.add(start);
              });
    var whole = new ArrayList<Train>();
    for (var train : trains) {
      if (followers.contains(train)) continue;
      var legs = new ArrayList<>(train.legs());
      var last = train;
      for (var part = next.get(train); part != null; part = next.get(part)) {
        var end = legs.removeLast();
        int depart = part.legs().getFirst().depart();
        legs.add(
            new Leg(
                end.from(),
                end.to(),
                end.depart(),
                Math.min(end.arrive(), depart),
                depart,
                end.trainType()));
        legs.addAll(part.legs());
        last = part;
      }
      whole.add(
          new Train(
              train.id(),
              train.trainType(),
              train.destination(),
              List.copyOf(legs),
              train.first(),
              last.last()));
    }
    return List.copyOf(whole);
  }

  private static boolean follows(Leg end, Leg start) {
    int wait = start.depart() - end.arrive();
    return end.to().equals(start.from())
        && !end.from().equals(start.to())
        && wait >= -EARLY
        && wait <= LATE;
  }

  List<Train> trains(Map<String, Map<String, List<Call>>> directions) {
    var ways = ways(directions);
    var shortest = new HashMap<Hop, Integer>();
    var patterns = new HashSet<Pattern>();
    for (var way : ways) {
      for (var run : way.runs()) {
        for (int i = 1; i < run.size(); i++) {
          var before = run.get(i - 1);
          var after = run.get(i);
          var hop = new Hop(way.order().get(before.at()), way.order().get(after.at()));
          shortest.merge(hop, after.call().minute() - before.call().minute(), Math::min);
          patterns.add(new Pattern(before.call().trainType(), hop));
        }
      }
    }
    var trains = new ArrayList<Train>();
    var used = new HashMap<Long, Integer>();
    for (var way : ways) {
      for (var run : way.runs()) {
        var legs = legs(way.order(), run, shortest, patterns);
        if (legs.isEmpty()) continue;
        var first = run.getFirst();
        int at = way.reversed() ? path.size() - 1 - first.at() : first.at();
        long slot =
            ((number * 2L + (way.reversed() ? 1 : 0)) * STATIONS + offset + at) * DAY
                + first.call().minute()
                - DAY_START;
        long same = used.merge(slot, 1, Integer::sum) - 1L;
        var destination = first.call().destination();
        trains.add(
            new Train(
                FIRST_ID + slot + same * LINES * 2 * STATIONS * DAY,
                first.call().trainType(),
                destination == null ? null : destination.stationId(),
                legs,
                first.call(),
                run.getLast().call()));
      }
    }
    return List.copyOf(trains);
  }

  private Map<String, Map<String, List<Call>>> bothWays(
      Map<String, Map<String, List<Call>>> directions) {
    var totals = new HashMap<String, Integer>();
    directions.forEach(
        (direction, calls) -> totals.merge(railway(direction), votes(calls), Integer::sum));
    var turns = new HashMap<String, Integer>();
    var named = new HashMap<String, Integer>();
    directions.forEach(
        (direction, calls) -> {
          int turn = Integer.signum(2 * votes(calls) - totals.get(railway(direction)));
          turns.put(direction, turn);
          named.merge(direction.substring(railway(direction).length()), turn, Integer::sum);
        });
    var ways = new HashMap<String, Map<String, List<Call>>>();
    for (String direction : directions.keySet().stream().sorted().toList()) {
      int turn = turns.get(direction);
      if (turn == 0)
        turn = Integer.signum(named.get(direction.substring(railway(direction).length())));
      if (turn == 0) continue;
      var board = ways.computeIfAbsent(String.valueOf(turn), k -> new HashMap<>());
      directions
          .get(direction)
          .forEach(
              (station, calls) -> {
                var known = board.computeIfAbsent(station, k -> new ArrayList<>());
                var again = Set.copyOf(known.stream().map(TrainLinks::numbered).toList());
                for (var call : calls)
                  if (call.number() == null || !again.contains(numbered(call))) known.add(call);
              });
    }
    return ways;
  }

  private static String railway(String direction) {
    int end = direction.indexOf('\t');
    return end < 0 ? "" : direction.substring(0, end);
  }

  private static String numbered(Call call) {
    return call.number() + "@" + call.minute();
  }

  private List<Way> ways(Map<String, Map<String, List<Call>>> tables) {
    var directions = tables.size() > 2 ? bothWays(tables) : tables;
    boolean flagged =
        directions.values().stream()
            .flatMap(calls -> calls.values().stream())
            .flatMap(List::stream)
            .anyMatch(Call::origin);
    var votes = new HashMap<String, Integer>();
    directions.forEach((direction, calls) -> votes.put(direction, votes(calls)));
    int total = votes.values().stream().mapToInt(Integer::intValue).sum();
    var ways = new ArrayList<Way>();
    for (String direction : directions.keySet().stream().sorted().toList()) {
      int balance = 2 * votes.get(direction) - total;
      if (balance == 0) continue;
      var order = balance > 0 ? path : path.reversed();
      var calls = directions.get(direction);
      var runs =
          acrossTypes(
              order,
              link(order.stream().map(s -> calls.getOrDefault(s, List.of())).toList()),
              flagged);
      runs.sort(
          Comparator.<List<Stop>>comparingInt(run -> run.getFirst().at())
              .thenComparingInt(run -> run.getFirst().call().minute())
              .thenComparing(run -> String.valueOf(run.getFirst().call().trainType()))
              .thenComparing(run -> String.valueOf(run.getFirst().call().destination()))
              .thenComparing(run -> String.valueOf(run.getFirst().call().number())));
      ways.add(new Way(balance < 0, order, runs));
    }
    return ways;
  }

  private int votes(Map<String, List<Call>> calls) {
    int votes = 0;
    for (var station : calls.entrySet()) {
      int at = path.indexOf(station.getKey());
      if (at < 0) continue;
      for (var call : station.getValue()) {
        String target = call.destination() == null ? null : target(call.destination());
        if (target != null && path.contains(target))
          votes += Integer.signum(path.indexOf(target) - at);
      }
    }
    return votes;
  }

  private String target(Destination destination) {
    String code = destination.code().replace("odpt.Station:", "");
    String station = destination.stationId();
    String exit =
        EXITS.stream()
            .filter(row -> row[0].equals(line) && code.startsWith(row[1] + "."))
            .map(row -> row[2])
            .findFirst()
            .orElse(null);
    String target = exit == null ? station : exit;
    if (target != null && path.contains(target)) return target;
    var paths = TrainRoute.paths(line);
    if (target != null && paths.size() > 1)
      for (var other : paths)
        if (other.contains(target))
          return path.stream().filter(other::contains).findFirst().orElse(NOWHERE);
    return offset > 0 ? NOWHERE : exit;
  }

  static List<List<Stop>> link(List<List<Call>> board) {
    var services = new LinkedHashMap<Service, List<List<Call>>>();
    for (int at = 0; at < board.size(); at++) {
      for (var call : board.get(at)) {
        services
            .computeIfAbsent(
                new Service(call),
                key -> Stream.<List<Call>>generate(ArrayList::new).limit(board.size()).toList())
            .get(at)
            .add(call);
      }
    }
    var runs = new ArrayList<List<Stop>>();
    for (var stations : services.values()) runs.addAll(join(stations));
    return runs;
  }

  private static List<List<Stop>> join(List<List<Call>> stations) {
    var runs = new ArrayList<List<Stop>>();
    for (int at = 0; at < stations.size(); at++) {
      var calls = stations.get(at);
      if (calls.isEmpty()) continue;
      calls.sort(Comparator.comparingInt(Call::minute));
      runs.sort(
          Comparator.comparingDouble(
              run -> run.getLast().call().minute() - 1.6 * run.getLast().at()));
      var joined = new HashSet<Integer>();
      int next = 0;
      for (var run : runs) {
        int gap = at - run.getLast().at();
        int left = run.getLast().call().minute();
        long earliest = left + Math.max(1, Math.round(0.6 * gap));
        int k = next;
        while (k < calls.size() && (calls.get(k).minute() < earliest || calls.get(k).origin())) k++;
        if (k == calls.size() || calls.get(k).minute() > left + 4 * gap + 14) continue;
        run.add(new Stop(at, calls.get(k)));
        joined.add(k);
        next = k + 1;
      }
      for (int k = 0; k < calls.size(); k++) {
        if (!joined.contains(k)) runs.add(new ArrayList<>(List.of(new Stop(at, calls.get(k)))));
      }
    }
    return runs;
  }

  private List<List<Stop>> acrossTypes(List<String> order, List<List<Stop>> runs, boolean flagged) {
    var starts = new ArrayList<List<Stop>>();
    var others = new ArrayList<List<Stop>>();
    for (var run : runs) {
      var first = run.getFirst();
      boolean middle =
          first.at() > 0 && !first.call().origin() && (first.call().number() == null || flagged);
      (middle ? starts : others).add(run);
    }
    starts.sort(
        Comparator.<List<Stop>>comparingInt(run -> run.getFirst().at())
            .thenComparingInt(run -> run.getFirst().call().minute()));
    others.sort(Comparator.comparingInt(run -> run.getLast().call().minute()));
    var whole = new ArrayList<List<Stop>>();
    for (var run : others) whole.add(extend(order, run, starts, flagged));
    while (!starts.isEmpty()) whole.add(extend(order, starts.removeFirst(), starts, flagged));
    return whole;
  }

  private List<Stop> extend(
      List<String> order, List<Stop> run, List<List<Stop>> starts, boolean flagged) {
    while (true) {
      var last = run.getLast();
      var call = last.call();
      if ((call.number() != null && !flagged) || call.destination() == null) return run;
      String target = target(call.destination());
      if (target != null && order.indexOf(target) <= last.at()) return run;
      var next =
          starts.stream()
              .filter(start -> call.destination().equals(start.getFirst().call().destination()))
              .filter(
                  start ->
                      call.number() != null
                          ? start.getFirst().at() == last.at() + 1
                          : !Objects.equals(call.trainType(), start.getFirst().call().trainType()))
              .filter(start -> reachable(last, start.getFirst()))
              .min(Comparator.comparingInt(start -> start.getFirst().call().minute()));
      if (next.isEmpty()) return run;
      starts.remove(next.get());
      run.addAll(next.get());
    }
  }

  private static boolean reachable(Stop from, Stop to) {
    int gap = to.at() - from.at();
    int minutes = to.call().minute() - from.call().minute();
    return gap > 0 && minutes >= Math.max(1, Math.round(0.6 * gap)) && minutes <= 2 * gap + 8;
  }

  private List<Leg> legs(
      List<String> order, List<Stop> run, Map<Hop, Integer> shortest, Set<Pattern> patterns) {
    var legs = new ArrayList<Leg>();
    for (int i = 1; i < run.size(); i++) {
      var before = run.get(i - 1);
      String from = order.get(before.at());
      String to = order.get(run.get(i).at());
      int depart = before.call().minute() * 60;
      int leave = run.get(i).call().minute() * 60;
      int ride = shortest.get(new Hop(from, to)) * 60 - DWELL;
      legs.add(
          new Leg(
              from, to, depart, Math.min(depart + ride, leave), leave, before.call().trainType()));
    }
    var last = run.getLast();
    if (last.call().destination() == null) return List.copyOf(legs);
    String from = order.get(last.at());
    String to = target(last.call().destination());
    if (to == null) to = order.getLast();
    int gap = order.indexOf(to) - last.at();
    if (gap <= 0) return List.copyOf(legs);
    for (var hop : List.of(new Hop(from, to), new Hop(to, from))) {
      boolean known = gap == 1 || patterns.contains(new Pattern(last.call().trainType(), hop));
      if (!known || !shortest.containsKey(hop)) continue;
      int depart = last.call().minute() * 60;
      int arrive = depart + shortest.get(hop) * 60 - DWELL;
      legs.add(new Leg(from, to, depart, arrive, arrive, last.call().trainType()));
      break;
    }
    var shuttle = TrainRoute.shuttle(line);
    if (legs.isEmpty() && shuttle != null) {
      int depart = last.call().minute() * 60;
      int arrive = depart + shuttle;
      legs.add(new Leg(from, to, depart, arrive, arrive, last.call().trainType()));
    }
    return List.copyOf(legs);
  }
}
