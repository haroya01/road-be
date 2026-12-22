package com.haroya.road.odpt;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.haroya.road.common.ApiException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.JsonNode;

record TrainBoard(
    String source,
    int schemaVersion,
    String scope,
    boolean complete,
    List<String> missing,
    List<String> allowedLines,
    Instant asOf,
    Instant validUntil,
    int effectiveIntervalSec,
    @JsonInclude(JsonInclude.Include.NON_NULL) Instant nextUpdateAt,
    List<Train> items,
    Map<String, Integer> dropped) {
  private static final String SHINJUKU = "8bc738b932";
  private static final Map<String, String> KINDS =
      Map.ofEntries(
          Map.entry("Local", "各停"),
          Map.entry("Rapid", "快速"),
          Map.entry("ChuoSpecialRapid", "中央特快"),
          Map.entry("SpecialRapid", "特別快速"),
          Map.entry("OmeSpecialRapid", "青梅特快"),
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
      Instant validUntil,
      String railway,
      String railDirection,
      List<String> viaRailway,
      Integer carComposition,
      String trainType,
      Instant providerValidUntil) {
    Train {
      Objects.requireNonNull(line);
      Objects.requireNonNull(from);
      Objects.requireNonNull(number);
      Objects.requireNonNull(positionAt);
      Objects.requireNonNull(validUntil);
      viaRailway = viaRailway == null ? List.of() : List.copyOf(viaRailway);
    }

    @JsonProperty(value = "dc:date", access = JsonProperty.Access.READ_ONLY)
    Instant date() {
      return positionAt;
    }

    @JsonProperty(value = "delay", access = JsonProperty.Access.READ_ONLY)
    Integer delay() {
      return delaySeconds;
    }
  }

  record Batch(
      Instant fetched,
      Instant until,
      int interval,
      boolean shinjuku,
      List<Train> items,
      Map<String, Integer> dropped) {
    Batch {
      Objects.requireNonNull(fetched);
      Objects.requireNonNull(until);
      items = List.copyOf(items);
      dropped = dropped == null ? Map.of() : Map.copyOf(dropped);
    }

    Instant nextUpdateAt() {
      return fetched.plusSeconds(interval);
    }
  }

  static TrainBoard combine(
      String source, List<Batch> batches, Instant now, boolean once, List<String> missing) {
    Instant asOf =
        batches.stream().map(Batch::fetched).min(Comparator.naturalOrder()).orElseThrow();
    int interval =
        Math.max(
            Operator.FeedType.TRAINS.minimumSeconds(),
            batches.stream().mapToInt(Batch::interval).min().orElseThrow());
    Instant nextUpdateAt =
        once
            ? null
            : batches.stream()
                .map(Batch::nextUpdateAt)
                .min(Comparator.naturalOrder())
                .orElseThrow();
    var allowed =
        batches.stream().anyMatch(Batch::shinjuku) ? List.of(SHINJUKU) : List.<String>of();
    var items = new LinkedHashSet<Train>();
    var dropped = new HashMap<String, Integer>();
    for (var batch : batches) {
      batch.dropped().forEach((name, count) -> dropped.merge(name, count, Integer::sum));
      for (var item : batch.items()) {
        String reason = null;
        if (!(once ? batch.fetched() : now).isBefore(item.validUntil())) reason = "expired";
        else if (item.railway() == null
            && ("JR-East".equals(item.operator())
                || (item.to() != null
                    && !TrainRoute.adjacent(item.line(), item.from(), item.to()))))
          reason = "legacyRoute";
        else if (items.contains(item)) reason = "duplicate";
        else if (items.size() >= 2000) reason = "limit";
        if (reason == null) items.add(item);
        else dropped.merge(reason, 1, Integer::sum);
      }
    }
    Instant end = items.stream().map(Train::validUntil).max(Comparator.naturalOrder()).orElse(asOf);
    return new TrainBoard(
        source,
        2,
        "all",
        items.size() < 2000,
        missing,
        allowed,
        asOf,
        end,
        interval,
        nextUpdateAt,
        List.copyOf(items),
        Map.copyOf(dropped));
  }

  static FeedStore.Saved<Batch> parse(
      Operator op, StationIndex.Links links, List<JsonNode> rows, Instant now) {
    return parse(op, links, rows, now, Instant.MAX);
  }

  static FeedStore.Saved<Batch> parse(
      Operator op, StationIndex.Links links, List<JsonNode> rows, Instant now, Instant accessEnd) {
    int interval = FeedTime.interval(Operator.FeedType.TRAINS, rows);
    var items = new ArrayList<Train>();
    var dropped = new HashMap<String, Integer>();
    for (var row : rows) {
      String reason;
      try {
        reason = add(op, links, row, now, accessEnd, items);
      } catch (ApiException malformed) {
        reason = "invalidDate";
      }
      if (reason != null) dropped.merge(reason, 1, Integer::sum);
    }
    boolean allowed =
        links.lines("odpt.Railway:Toei.Shinjuku").stream()
            .anyMatch(line -> line.id().equals(SHINJUKU));
    Instant end = items.stream().map(Train::validUntil).max(Comparator.naturalOrder()).orElse(now);
    var batch = new Batch(now, end, interval, allowed, items, dropped);
    return new FeedStore.Saved<>(batch, batch.nextUpdateAt(), end);
  }

  private static String add(
      Operator op,
      StationIndex.Links links,
      JsonNode row,
      Instant now,
      Instant accessEnd,
      List<Train> items) {
    Instant stamp = FeedTime.reportedAt(row, now);
    if (stamp == null) return "invalidDate";
    Instant provider = FeedTime.validity(row);
    int lifetime = Math.clamp(2L * FeedTime.frequency(row), FeedTime.TRAIN_LIFETIME, 300);
    Instant expires =
        FeedTime.earlier(FeedTime.earlier(stamp.plusSeconds(lifetime), provider), accessEnd);
    if (!now.isBefore(expires)) return "expired";
    String railway = row.path("odpt:railway").asString("");
    var end = row.path("odpt:toStation");
    if (!end.isMissingNode() && !end.isNull() && !end.isString()) return "unknownTo";
    var route =
        TrainRoute.resolve(
            op, links, railway, row.path("odpt:fromStation").asString(""), end.asString(""));
    if (route.failure() != null) return route.failure();
    var date = stamp.atZone(ZoneId.of("Asia/Tokyo")).minusHours(3).toLocalDate();
    var reportedDelay = row.path("odpt:delay");
    int seconds =
        reportedDelay.isIntegralNumber() && reportedDelay.canConvertToInt()
            ? reportedDelay.asInt()
            : -1;
    Integer delay = seconds >= 0 && seconds <= 86400 ? seconds : null;
    String type = row.path("odpt:trainType").asString("");
    var destination = row.path("odpt:destinationStation");
    if (destination.isArray()) destination = destination.path(0);
    var via = row.path("odpt:viaRailway");
    List<String> railways =
        via.isArray()
            ? via.values().stream().filter(JsonNode::isString).map(JsonNode::asString).toList()
            : via.isString() ? List.of(via.asString()) : List.of();
    int cars = row.path("odpt:carComposition").asInt(0);
    items.add(
        new Train(
            route.line(),
            row.path("odpt:trainNumber").asString(""),
            route.from(),
            route.to(),
            links.destination(destination.asString("")),
            KINDS.get(type.substring(type.lastIndexOf('.') + 1)),
            op.id(),
            "odptTrain",
            date.toString(),
            stamp,
            route.to() == null ? "nearStation" : "between",
            delay,
            delay == null ? null : "run",
            delay == null ? null : stamp,
            expires,
            railway,
            row.path("odpt:railDirection").asString(null),
            railways,
            cars > 0 ? cars : null,
            type.isBlank() ? null : type,
            provider));
    return null;
  }
}
