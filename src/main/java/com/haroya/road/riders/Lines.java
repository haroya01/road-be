package com.haroya.road.riders;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
class Lines {
  private final Map<String, Set<String>> served;

  Lines() throws IOException {
    try (var reader =
        new BufferedReader(
            new InputStreamReader(
                new ClassPathResource("flag-stations.tsv").getInputStream(),
                StandardCharsets.UTF_8))) {
      served =
          reader
              .lines()
              .filter(line -> !line.startsWith("#"))
              .map(line -> line.split("\t", -1))
              .collect(
                  Collectors.toUnmodifiableMap(row -> row[0], row -> Set.of(row[4].split(","))));
    }
  }

  boolean joins(String line, String a, String b) {
    return !a.equals(b) && serves(line, a) && serves(line, b);
  }

  boolean serves(String line, String station) {
    return served.getOrDefault(station, Set.of()).contains(line);
  }
}
