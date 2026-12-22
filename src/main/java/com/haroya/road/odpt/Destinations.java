package com.haroya.road.odpt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.core.io.ClassPathResource;

final class Destinations {
  private static final Map<String, String> STATIONS = read();

  private Destinations() {}

  static String station(String code) {
    return code == null ? null : STATIONS.get(code);
  }

  private static Map<String, String> read() {
    try {
      return new ClassPathResource("odpt-destinations.tsv")
          .getContentAsString(StandardCharsets.UTF_8)
          .lines()
          .filter(line -> !line.startsWith("#"))
          .map(line -> line.split("\t"))
          .collect(Collectors.toUnmodifiableMap(row -> row[0], row -> row[1]));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
