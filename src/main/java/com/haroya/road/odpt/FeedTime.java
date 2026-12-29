package com.haroya.road.odpt;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import tools.jackson.databind.JsonNode;

final class FeedTime {
  static final int TRAIN_LIFETIME = 180;

  private FeedTime() {}

  static Instant instant(JsonNode row, String name) {
    String value = row.path(name).asString("");
    if (value.isBlank()) return null;
    try {
      return OffsetDateTime.parse(value.replaceFirst("([+-][0-9]{2})([0-9]{2})$", "$1:$2"))
          .toInstant();
    } catch (DateTimeParseException e) {
      throw OdptError.UNAVAILABLE.exception();
    }
  }

  static Instant reportedAt(JsonNode row, Instant now) {
    Instant stamp = instant(row, "dc:date");
    if (stamp == null || !stamp.isAfter(now)) return stamp;
    if (stamp.isAfter(now.plusSeconds(30))) throw OdptError.UNAVAILABLE.exception();
    return now;
  }

  static Instant validity(JsonNode row) {
    return earlier(instant(row, "dct:valid"), instant(row, "dc:valid"));
  }

  static Instant earlier(Instant a, Instant b) {
    return a == null || (b != null && b.isBefore(a)) ? b : a;
  }

  static int frequency(JsonNode row) {
    var hint = row.path("odpt:frequency");
    return hint.isIntegralNumber() && hint.canConvertToInt() ? Math.max(hint.asInt(), 0) : 0;
  }

  static int interval(Operator.FeedType type, List<JsonNode> rows) {
    int minimum = type.minimumSeconds();
    return Math.max(
        minimum,
        rows.stream().mapToInt(FeedTime::frequency).filter(i -> i > 0).min().orElse(minimum));
  }
}
