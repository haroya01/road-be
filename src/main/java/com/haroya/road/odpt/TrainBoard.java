package com.haroya.road.odpt;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

record TrainBoard(
    String source,
    int schemaVersion,
    String scope,
    boolean complete,
    List<String> allowedLines,
    Instant asOf,
    Instant validUntil,
    int effectiveIntervalSec,
    List<Train> items) {
  private static final String SHINJUKU = "8bc738b932";
  private static final Map<String, String> KINDS =
      Map.ofEntries(
          Map.entry("Local", "各停"),
          Map.entry("Rapid", "快速"),
          Map.entry("Express", "急行"),
          Map.entry("SemiExpress", "準急"),
          Map.entry("LimitedExpress", "特急"),
          Map.entry("RapidLimitedExpress", "快特"),
          Map.entry("AirportRapidLimitedExpress", "エアポート快特"),
          Map.entry("AccessExpress", "アクセス特急"),
          Map.entry("CommuterLimitedExpress", "通勤特急"),
          Map.entry("CommuterExpress", "通勤急行"),
          Map.entry("RapidExpress", "快速急行"));

  record Train(
      String line,
      String number,
      String from,
      String to,
      String destination,
      String kind,
      String operator,
      String sourceKind,
      String serviceDay,
      Instant positionAt,
      String positionKind,
      Integer delaySeconds,
      String delayScope,
      Instant delayAt,
      Instant validUntil) {
    @JsonProperty(value = "dc:date", access = JsonProperty.Access.READ_ONLY)
    Instant date() {
      return positionAt;
    }

    @JsonProperty(value = "delay", access = JsonProperty.Access.READ_ONLY)
    Integer delay() {
      return delaySeconds;
    }
  }

  record Batch(Instant fetched, Instant until, int interval, boolean shinjuku, List<Train> items) {}

  static TrainBoard combine(String source, List<Batch> batches, Instant now, boolean once) {
    Instant asOf =
        batches.stream().map(Batch::fetched).min(Comparator.naturalOrder()).orElseThrow();
    Instant end = batches.stream().map(Batch::until).min(Comparator.naturalOrder()).orElseThrow();
    int interval = batches.stream().mapToInt(Batch::interval).min().orElseThrow();
    var allowed =
        batches.stream().anyMatch(Batch::shinjuku) ? List.of(SHINJUKU) : List.<String>of();
    var items =
        batches.stream()
            .flatMap(
                b ->
                    b.items().stream()
                        .filter(t -> (once ? b.fetched() : now).isBefore(t.validUntil())))
            .distinct()
            .limit(2000)
            .toList();
    return new TrainBoard(
        source, 2, "all", items.size() < 2000, allowed, asOf, end, interval, items);
  }

  static FeedStore.Saved<Batch> parse(
      Operator op, StationIndex.Links links, List<JsonNode> rows, Instant now) {
    Instant end = Instant.MAX;
    int interval = Integer.MAX_VALUE;
    for (var row : rows) {
      Instant valid = OdptRelay.instant(row, "dc:valid");
      if (valid != null && valid.isBefore(end)) end = valid;
      int frequency = row.path("odpt:frequency").asInt(0);
      if (frequency > 0) interval = Math.min(interval, frequency);
    }
    if (!end.isAfter(now)) throw OdptError.UNAVAILABLE.exception();
    if (interval == Integer.MAX_VALUE) {
      interval =
          end.equals(Instant.MAX) ? 30 : Math.clamp(Duration.between(now, end).toSeconds(), 1, 120);
    }
    long lifetime = Math.min(120, 2L * interval);
    if (end.isAfter(now.plusSeconds(lifetime))) end = now.plusSeconds(lifetime);
    var items = new ArrayList<Train>();
    for (var row : rows) {
      var stamp = OdptRelay.instant(row, "dc:date");
      if (stamp == null) continue;
      String from = row.path("odpt:fromStation").asString("");
      String to = row.path("odpt:toStation").asString("");
      for (var line : links.lines(row.path("odpt:railway").asString(""))) {
        if (!line.stops().containsKey(from) || (!to.isBlank() && !line.stops().containsKey(to)))
          continue;
        var date = stamp.atZone(ZoneId.of("Asia/Tokyo")).minusHours(3).toLocalDate();
        int seconds = row.path("odpt:delay").asInt(-1);
        Integer delay = seconds >= 0 && seconds <= 86400 ? seconds : null;
        var type = row.path("odpt:trainType").asString("");
        var destination = row.path("odpt:destinationStation");
        if (destination.isArray()) destination = destination.path(0);
        Instant expires = stamp.plusSeconds(lifetime);
        if (end.isBefore(expires)) expires = end;
        items.add(
            new Train(
                line.id(),
                row.path("odpt:trainNumber").asString(""),
                line.stops().get(from),
                line.stops().get(to),
                links.ids().get(destination.asString("")),
                KINDS.get(type.substring(type.lastIndexOf('.') + 1)),
                op.id(),
                "odptTrain",
                date.toString(),
                stamp,
                to.isBlank() ? "nearStation" : "between",
                delay,
                delay == null ? null : "run",
                delay == null ? null : stamp,
                expires));
        break;
      }
    }
    boolean allowed =
        links.railways().values().stream()
            .flatMap(List::stream)
            .anyMatch(l -> l.id().equals(SHINJUKU));
    var batch = new Batch(now, end, interval, allowed, List.copyOf(items));
    Instant refresh = now.plusSeconds(interval);
    return new FeedStore.Saved<>(batch, end.isBefore(refresh) ? end : refresh, end);
  }
}
