package com.haroya.road.flag;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

record Station(String name, double latitudeRad, double longitudeRad, Set<String> lines) {
  private static final double EQUATORIAL_RADIUS = 6_378_137;
  private static final double ECCENTRICITY_SQUARED = 0.00669437999014;

  Station {
    lines = Set.copyOf(lines);
  }

  static Map<String, Station> load() throws IOException {
    var resource = Objects.requireNonNull(Station.class.getResourceAsStream("/flag-stations.tsv"));
    try (var reader = new BufferedReader(new InputStreamReader(resource, StandardCharsets.UTF_8))) {
      return reader
          .lines()
          .filter(row -> !row.startsWith("#"))
          .map(row -> row.split("\t", -1))
          .collect(Collectors.toUnmodifiableMap(fields -> fields[0], Station::fromMercator));
    }
  }

  private static Station fromMercator(String[] fields) {
    double longitude = Double.parseDouble(fields[2]) / EQUATORIAL_RADIUS;
    double latitude = Math.atan(Math.sinh(Double.parseDouble(fields[3]) / EQUATORIAL_RADIUS));
    return new Station(fields[1], latitude, longitude, Set.of(fields[4].split(",", -1)));
  }

  double metersTo(Station other) {
    double midpoint = (latitudeRad + other.latitudeRad) / 2;
    double sin = Math.sin(midpoint);
    double w2 = 1 - ECCENTRICITY_SQUARED * sin * sin;
    double primeVerticalRadius = EQUATORIAL_RADIUS / Math.sqrt(w2);
    double meridianRadius = primeVerticalRadius * (1 - ECCENTRICITY_SQUARED) / w2;
    double north = (latitudeRad - other.latitudeRad) * meridianRadius;
    double east = (longitudeRad - other.longitudeRad) * primeVerticalRadius * Math.cos(midpoint);
    return Math.hypot(north, east);
  }
}
