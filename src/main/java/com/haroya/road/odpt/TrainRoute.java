package com.haroya.road.odpt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.io.ClassPathResource;

record TrainRoute(String line, String from, String to, String failure) {
  private static final Set<String> HOPS = readHops();

  private static Set<String> readHops() {
    try {
      return new ClassPathResource("odpt-hops.tsv")
          .getContentAsString(StandardCharsets.UTF_8)
          .lines()
          .filter(s -> !s.startsWith("#"))
          .collect(Collectors.toUnmodifiableSet());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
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
