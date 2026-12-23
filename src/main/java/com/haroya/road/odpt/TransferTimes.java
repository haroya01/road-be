package com.haroya.road.odpt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.core.io.ClassPathResource;

final class TransferTimes {
  private static final int SAME_LINE = 300;
  private static final int UNKNOWN = 600;
  private static final Map<String, Integer> SECONDS = read();

  private TransferTimes() {}

  private static Map<String, Integer> read() {
    try {
      return new ClassPathResource("transfers.tsv")
          .getContentAsString(StandardCharsets.UTF_8)
          .lines()
          .filter(s -> !s.startsWith("#"))
          .map(s -> s.split("\t", -1))
          .collect(
              Collectors.toUnmodifiableMap(
                  f -> key(f[0], f[1], f[2]), f -> Integer.parseInt(f[3]) * 60));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String key(String station, String a, String b) {
    return a.compareTo(b) < 0 ? station + "\t" + a + "\t" + b : station + "\t" + b + "\t" + a;
  }

  static int seconds(String station, String from, String to) {
    return from.equals(to) ? SAME_LINE : SECONDS.getOrDefault(key(station, from, to), UNKNOWN);
  }
}
