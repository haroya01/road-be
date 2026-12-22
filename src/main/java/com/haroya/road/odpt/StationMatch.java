package com.haroya.road.odpt;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;

final class StationMatch {
  private static final double RADIUS = 6378137;

  private record Candidate(String id, double x, double y, String line) {}

  record Stop(String id, String line, String railway) {}

  private final Map<String, List<Candidate>> names = new HashMap<>();
  private final Operator operator;

  StationMatch(Operator operator) throws IOException {
    this.operator = operator;
    try (var reader =
        new java.io.BufferedReader(
            new java.io.InputStreamReader(
                new ClassPathResource("flag-stations.tsv").getInputStream(),
                StandardCharsets.UTF_8))) {
      String row;
      while ((row = reader.readLine()) != null) {
        if (row.startsWith("#")) continue;
        var fields = row.split("\t", -1);
        for (String line : fields[4].split(",", -1)) {
          if (!operator.lines().contains(line)) continue;
          var candidate =
              new Candidate(
                  fields[0], Double.parseDouble(fields[2]), Double.parseDouble(fields[3]), line);
          var spellings = new HashSet<>(List.of(StationIndex.plain(fields[1])));
          for (String name : fields[1].split("・", -1)) spellings.add(StationIndex.plain(name));
          for (String name : spellings)
            names.computeIfAbsent(name, ignored -> new ArrayList<>()).add(candidate);
        }
      }
    }
  }

  String credit() {
    return operator.credit() + " / 公共交通オープンデータセンター (ODPT)";
  }

  String terms() {
    if (operator.challenge()) return "CHALLENGE";
    return operator.credit().contains("CC BY 4.0") ? "CC_BY_4_0" : "ODPT_STANDARD";
  }

  Stop find(JsonNode row) {
    if (!row.path("geo:lat").isNumber() || !row.path("geo:long").isNumber()) return null;
    double latitude = row.path("geo:lat").asDouble();
    double longitude = row.path("geo:long").asDouble();
    if (!(latitude >= 20 && latitude <= 46 && longitude >= 122 && longitude <= 154)) return null;
    double lat = Math.toRadians(latitude);
    double x = Math.toRadians(longitude) * RADIUS;
    double y = Math.log(Math.tan(Math.PI / 4 + lat / 2)) * RADIUS;
    String railway = row.path("odpt:railway").asString("");
    String name = row.path("dc:title").asString(row.at("/odpt:stationTitle/ja").asString(""));
    var lines = operator.routes(railway);
    Stop found = null;
    for (var candidate : names.getOrDefault(StationIndex.plain(name), List.of())) {
      if (!lines.contains(candidate.line())
          || Math.hypot(x - candidate.x(), y - candidate.y()) * Math.cos(lat) > 300) continue;
      if (found != null) return null;
      found = new Stop(candidate.id(), candidate.line(), railway);
    }
    return found;
  }
}
