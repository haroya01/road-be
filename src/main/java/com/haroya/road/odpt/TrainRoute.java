package com.haroya.road.odpt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.core.io.ClassPathResource;

record TrainRoute(String line, String from, String to, String failure) {
  private static final double SHUTTLE_SPEED = 30 / 3.6;
  private static final Set<String> HOPS = readHops();

  private static Set<String> readHops() {
    return Set.copyOf(read("odpt-hops.tsv"));
  }

  private static List<String> read(String file) {
    try {
      return new ClassPathResource(file)
          .getContentAsString(StandardCharsets.UTF_8)
          .lines()
          .filter(s -> !s.startsWith("#"))
          .toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static final Map<String, Map<String, List<String>>> GRAPHS = graphs();
  private static final Map<String, List<List<String>>> PATHS = paths();
  private static final Map<String, List<String>> RINGS = rings();
  private static final Map<String, String> DIRECTIONS = directions();
  private static final Map<String, Integer> SHUTTLES = shuttles();

  private static Map<String, Map<String, List<String>>> graphs() {
    var graphs = new HashMap<String, Map<String, List<String>>>();
    for (String hop : HOPS) {
      var parts = hop.split("\t", -1);
      var graph = graphs.computeIfAbsent(parts[0], k -> new HashMap<>());
      graph.computeIfAbsent(parts[1], k -> new ArrayList<>()).add(parts[2]);
      graph.computeIfAbsent(parts[2], k -> new ArrayList<>()).add(parts[1]);
    }
    return graphs;
  }

  private static Map<String, List<String>> rings() {
    var result = new HashMap<String, List<String>>();
    GRAPHS.forEach(
        (line, graph) -> {
          if (graph.values().stream().anyMatch(n -> n.size() != 2)) return;
          String start = graph.keySet().stream().min(String::compareTo).orElseThrow();
          var ring = new ArrayList<String>();
          String previous = graph.get(start).getLast();
          for (String stop = start; ring.isEmpty() || !stop.equals(start); ) {
            ring.add(stop);
            var near = graph.get(stop);
            String next = near.getFirst().equals(previous) ? near.getLast() : near.getFirst();
            previous = stop;
            stop = next;
          }
          if (ring.size() == graph.size()) result.put(line, List.copyOf(ring));
        });
    return Map.copyOf(result);
  }

  private static Map<String, List<List<String>>> paths() {
    var result = new HashMap<String, List<List<String>>>();
    for (String row : read("odpt-paths.tsv")) {
      var fields = row.split("\t", -1);
      result
          .computeIfAbsent(fields[0], k -> new ArrayList<>())
          .add(List.of(fields[1].split(",", -1)));
    }
    result.replaceAll((line, paths) -> List.copyOf(paths));
    GRAPHS.forEach(
        (line, graph) -> {
          if (result.containsKey(line)) return;
          var ends =
              graph.keySet().stream().filter(s -> graph.get(s).size() == 1).sorted().toList();
          if (ends.size() != 2 || graph.values().stream().anyMatch(n -> n.size() > 2)) return;
          var path = new ArrayList<String>();
          String previous = null;
          String stop = ends.getFirst();
          path.add(stop);
          while (!stop.equals(ends.getLast())) {
            var neighbors = graph.get(stop);
            var next =
                neighbors.getFirst().equals(previous) ? neighbors.getLast() : neighbors.getFirst();
            path.add(next);
            previous = stop;
            stop = next;
          }
          result.put(line, List.of(List.copyOf(path)));
        });
    return Map.copyOf(result);
  }

  private static Map<String, Integer> shuttles() {
    var places = new HashMap<String, double[]>();
    for (String row : read("flag-stations.tsv")) {
      var fields = row.split("\t", -1);
      places.put(
          fields[0], new double[] {Double.parseDouble(fields[2]), Double.parseDouble(fields[3])});
    }
    var result = new HashMap<String, Integer>();
    PATHS.forEach(
        (line, paths) -> {
          var path = paths.getFirst();
          if (paths.size() > 1 || path.size() != 2) return;
          var a = places.get(path.getFirst());
          var b = places.get(path.getLast());
          double metres = Math.hypot(a[0] - b[0], a[1] - b[1]) / Math.cosh(a[1] / 6378137);
          result.put(line, (int) Math.max(120, Math.ceil(metres / SHUTTLE_SPEED / 60) * 60));
        });
    return Map.copyOf(result);
  }

  private static Map<String, String> directions() {
    var result = new HashMap<String, String>();
    PATHS.forEach(
        (line, paths) -> {
          for (var path : paths)
            for (int i = 1; i < path.size(); i++) {
              String a = path.get(i - 1);
              String b = path.get(i);
              result.put(line + "\t" + a + "\t" + b, "toward:" + path.getLast());
              result.put(line + "\t" + b + "\t" + a, "toward:" + path.getFirst());
            }
        });
    return Map.copyOf(result);
  }

  static List<String> path(String line) {
    var paths = paths(line);
    return paths.isEmpty() ? List.of() : paths.getFirst();
  }

  static List<List<String>> paths(String line) {
    return PATHS.getOrDefault(line, List.of());
  }

  static List<String> ring(String line) {
    return RINGS.getOrDefault(line, List.of());
  }

  static Integer shuttle(String line) {
    return SHUTTLES.get(line);
  }

  private static final Map<String, Set<String>> LINES =
      HOPS.stream()
          .map(hop -> hop.split("\t", -1))
          .flatMap(p -> Stream.of(Map.entry(p[1], p[0]), Map.entry(p[2], p[0])))
          .collect(
              Collectors.groupingBy(
                  Map.Entry::getKey,
                  Collectors.mapping(Map.Entry::getValue, Collectors.toUnmodifiableSet())));

  static Set<String> lines(String station) {
    return LINES.getOrDefault(station, Set.of());
  }

  static String direction(String line, String from, String to) {
    return to == null ? null : DIRECTIONS.get(line + "\t" + from + "\t" + to);
  }

  static boolean adjacent(String line, String a, String b) {
    return HOPS.contains(line + "\t" + a + "\t" + b) || HOPS.contains(line + "\t" + b + "\t" + a);
  }

  static TrainRoute resolve(
      Operator op, StationIndex.Links links, String railway, String start, String end) {
    var routes = op.routes(railway);
    if (routes.isEmpty()) return failed("unknownRailway");
    TrainRoute match = null;
    boolean hasFrom = false;
    boolean hasPair = false;
    for (var candidate : links.lines(railway)) {
      String line = candidate.id();
      if (!routes.contains(line)) continue;
      String from = candidate.stops().get(start);
      if (from == null) continue;
      hasFrom = true;
      String to = end.isBlank() ? null : candidate.stops().get(end);
      if (!end.isBlank() && to == null) continue;
      if (op.id().equals("Keikyu") && ("s004042".equals(from) || "s004042".equals(to)))
        return failed("outsideCoverage");
      hasPair = true;
      if (to != null && !adjacent(line, from, to)) continue;
      var next = new TrainRoute(line, from, to, null);
      if (match != null && !match.equals(next)) return failed("ambiguous");
      match = next;
    }
    if (match != null) return match;
    if (hasPair) return failed("nonAdjacent");
    return failed(hasFrom ? "unknownTo" : "unknownFrom");
  }

  private static TrainRoute failed(String reason) {
    return new TrainRoute(null, null, null, reason);
  }
}
