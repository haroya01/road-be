package com.haroya.road.odpt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;

final class StationCalendar {
  private static final Set<String> SUBWAY = Set.of("14e57b4c05", "5fb0195a0d", "ce2dc45024");

  private static final class Sapporo {
    static final Map<String, Set<String>> LINES = read();

    private static Map<String, Set<String>> read() {
      var stations = new HashMap<String, Set<String>>();
      try {
        var stops =
            new ClassPathResource("flag-stations.tsv").getContentAsString(StandardCharsets.UTF_8);
        stops
            .lines()
            .filter(row -> !row.startsWith("#"))
            .forEach(
                row -> {
                  var fields = row.split("\t", -1);
                  for (String line : fields[4].split(",", -1)) {
                    if (SUBWAY.contains(line))
                      stations.computeIfAbsent(fields[0], key -> new HashSet<>()).add(line);
                  }
                });
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      return stations;
    }
  }

  private static final LocalDate FIRST = LocalDate.of(2026, 12, 29);
  private static final LocalDate LAST = LocalDate.of(2027, 1, 3);
  private final ServiceDay service;
  private final Set<String> lines;
  private boolean municipal;
  private boolean regular;

  StationCalendar(ServiceDay service, String station) {
    this.service = service;
    lines =
        service.date().isBefore(FIRST) || service.date().isAfter(LAST)
            ? Set.of()
            : Sapporo.LINES.getOrDefault(station, Set.of());
  }

  String separate() {
    return !lines.isEmpty() && FIRST.equals(service.date())
        ? "SaturdayHoliday"
        : service.separate();
  }

  boolean accepts(String operator, String line, String day) {
    if (lines.isEmpty()) return true;
    if ("SapporoMunicipal".equals(operator) && lines.contains(line)) {
      if (!"SaturdayHoliday".equals(day)) return false;
      municipal = true;
    } else {
      if (!service.calendar().equals(day) && !service.separate().equals(day)) return false;
      regular = true;
    }
    return true;
  }

  ServiceDay summary() {
    return municipal && !regular
        ? new ServiceDay(service.date(), "SaturdayHoliday", "Holiday", false)
        : service;
  }
}
