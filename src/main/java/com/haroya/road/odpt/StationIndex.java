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

  private static String plain(String name) {
    return Normalizer.normalize(name, Normalizer.Form.NFKC)
        .replaceAll("[(][^)]*[)]|〈[^〉]*〉|[ ・]", "")
        .replace('ヶ', 'ケ');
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
      for (var stop : row.path("odpt:stationOrder")) {
        String code = stop.path("odpt:station").asString("");
        String title = stop.at("/odpt:stationTitle/ja").asString("");
        if (!code.isBlank() && !title.isBlank()) stops.put(code, plain(title));
      }
      for (String line : op.lines()) {
        var names = lines.get(line);
        Map<String, String> matches = new HashMap<>();
        stops.forEach(
            (code, name) -> {
              if (names.containsKey(name)) matches.put(code, names.get(name));
            });
        int count = new HashSet<>(matches.values()).size();
        if (count < 2
            || count * 5 < 3 * Math.min(stops.size(), new HashSet<>(names.values()).size()))
          continue;
        railways.computeIfAbsent(railway, id -> new ArrayList<>()).add(new Line(line, matches));
        ids.putAll(matches);
      }
    }
    return new Links(railways, ids);
  }
}
