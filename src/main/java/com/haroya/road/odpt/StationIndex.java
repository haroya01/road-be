package com.haroya.road.odpt;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;

final class StationIndex {
  private final Map<String, Map<String, String>> lines = new HashMap<>();
  private final Map<String, Set<String>> stations = new HashMap<>();

  StationIndex(List<Operator> operators) throws IOException {
    for (var op : operators) for (var line : op.lines()) lines.put(line, new HashMap<>());
    String tsv =
        new ClassPathResource("flag-stations.tsv").getContentAsString(StandardCharsets.UTF_8);
    tsv.lines()
        .filter(s -> !s.startsWith("#"))
        .forEach(
            row -> {
              var fields = row.split("\t", -1);
              for (String line : fields[4].split(",", -1)) {
                if (!lines.containsKey(line)) continue;
                stations.computeIfAbsent(fields[0], id -> new HashSet<>()).add(line);
                for (String name : fields[1].split("・", -1))
                  lines.get(line).put(plain(name), fields[0]);
                lines.get(line).put(plain(fields[1]), fields[0]);
              }
            });
  }

  boolean serves(Operator op, String id) {
    return !Collections.disjoint(op.lines(), stations.getOrDefault(id, Set.of()));
  }

  String stop(String line, String name) {
    return lines.getOrDefault(line, Map.of()).get(plain(name));
  }

  static String plain(String name) {
    return Normalizer.normalize(name, Normalizer.Form.NFKC)
        .replaceAll("[(][^)]*[)]|〈[^〉]*〉|<[^>]*>|[ ・]", "")
        .replace('ヶ', 'ケ')
        .replace('麴', '麹')
        .replace('曾', '曽');
  }

  record Line(String id, Map<String, String> stops) {
    Line {
      Objects.requireNonNull(id);
      stops = Map.copyOf(stops);
    }
  }

  record Links(Map<String, List<Line>> railways, Map<String, String> ids) {
    Links {
      railways =
          railways.entrySet().stream()
              .collect(
                  Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> List.copyOf(e.getValue())));
      ids = Map.copyOf(ids);
    }

    List<Line> lines(String railway) {
      return railways.getOrDefault(railway, List.of());
    }

    String destination(String code) {
      String id = ids.get(code);
      if (id != null) return id;
      int last = code.lastIndexOf('.');
      if (last < 0 || !code.startsWith("odpt.Station:")) return null;
      for (var line : lines(code.substring(0, last).replace("odpt.Station:", "odpt.Railway:"))) {
        String match = line.stops().get(code);
        if (match != null && id != null && !match.equals(id)) return null;
        if (match != null) id = match;
      }
      return id;
    }

    List<String> codes(String id) {
      return ids.entrySet().stream()
          .filter(e -> e.getValue().equals(id))
          .map(Map.Entry::getKey)
          .sorted()
          .toList();
    }
  }

  Links link(Operator op, List<JsonNode> rows) {
    Map<String, List<Line>> railways = new HashMap<>();
    Map<String, String> ids = new HashMap<>();
    for (var row : rows) {
      String railway = row.path("owl:sameAs").asString("");
      if (railway.isBlank()) continue;
      Map<String, String> stops = new HashMap<>();
      var conflicts = new HashSet<String>();
      for (var stop : row.path("odpt:stationOrder")) {
        String code = stop.path("odpt:station").asString("");
        String title = stop.at("/odpt:stationTitle/ja").asString("");
        if (code.isBlank() || title.isBlank()) continue;
        String name = plain(title);
        String last = stops.put(code, name);
        if (last != null && !last.equals(name)) conflicts.add(code);
      }
      for (String line : op.routes(railway)) {
        var matches = match(stops, lines.get(line));
        matches.keySet().removeAll(conflicts);
        if (!matches.isEmpty())
          railways.computeIfAbsent(railway, id -> new ArrayList<>()).add(new Line(line, matches));
      }
      if (op.feeds().contains(Operator.FeedType.FARES)) linkFares(op, stops, ids);
    }
    return new Links(railways, ids);
  }

  private void linkFares(Operator op, Map<String, String> stops, Map<String, String> ids) {
    for (String line : op.lines()) {
      var names = lines.get(line);
      var matches = match(stops, names);
      int count = new HashSet<>(matches.values()).size();
      if (count < 2 || count * 5 < 3 * Math.min(stops.size(), new HashSet<>(names.values()).size()))
        continue;
      ids.putAll(matches);
    }
  }

  private static Map<String, String> match(Map<String, String> stops, Map<String, String> names) {
    Map<String, String> matches = new HashMap<>();
    stops.forEach(
        (code, name) -> {
          if (names.containsKey(name)) matches.put(code, names.get(name));
        });
    return matches;
  }
}
