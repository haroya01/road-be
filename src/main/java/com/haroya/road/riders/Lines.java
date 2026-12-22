package com.haroya.road.riders;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
class Lines {
  private final Map<String, Set<String>> served = new HashMap<>();
  private final Map<String, String> stations = new HashMap<>();
  private final Map<String, Name> names = new HashMap<>();

  private record Name(String owner, String line) {}

  Lines() throws IOException {
    for (var row : rows("flag-stations.tsv")) {
      served.put(row[0], Set.of(row[4].split(",")));
      stations.put(row[0], row[1]);
    }
    for (var row : rows("line-names.tsv")) names.put(row[0], new Name(row[1], row[2]));
  }

  private static List<String[]> rows(String file) throws IOException {
    return new ClassPathResource(file)
        .getContentAsString(StandardCharsets.UTF_8)
        .lines()
        .filter(line -> !line.startsWith("#"))
        .map(line -> line.split("\t", -1))
        .toList();
  }

  String station(String id) {
    return stations.getOrDefault(id, id);
  }

  String name(String line) {
    return names.containsKey(line) ? names.get(line).line : line;
  }

  String owner(String line) {
    return names.containsKey(line) ? names.get(line).owner : "";
  }

  boolean joins(String line, String a, String b) {
    return !a.equals(b) && serves(line, a) && serves(line, b);
  }

  boolean serves(String line, String station) {
    return served.getOrDefault(station, Set.of()).contains(line);
  }
}
