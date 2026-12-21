package com.haroya.road.calendar;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class EventChanges {
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(
              DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
              DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
          .build();
  private static final Pattern ID = Pattern.compile("[a-z0-9-]{1,64}");
  private static final Pattern GRAPHEME = Pattern.compile("\\X");
  private static final Set<String> KITS =
      Set.of(
          "snowlight",
          "lantern",
          "fireworks",
          "petals",
          "hina",
          "sando",
          "sanctuary",
          "market",
          "promenade",
          "dolls");
  private static final Set<String> TIMES = Set.of("day", "night", "both");

  static void validate(String json) {
    JsonNode rows;
    try {
      rows = JSON.readTree(json);
    } catch (JacksonException e) {
      throw new IllegalArgumentException("Invalid events JSON", e);
    }
    if (!rows.isArray()) throw new IllegalArgumentException("Expected an event array");
    var ids = new HashSet<String>();
    for (int index = 0; index < rows.size(); index++) {
      JsonNode row = rows.get(index);
      String id = row.path("id").stringValue("");
      if (!ID.matcher(id).matches() || !ids.add(id) || !valid(row)) {
        throw new IllegalArgumentException("Invalid event at index " + index);
      }
    }
  }

  private static boolean valid(JsonNode row) {
    if (row.path("hidden").booleanValueOpt().orElse(false)) return row.size() == 2;
    if (row.hasNonNull("sourceName") && !row.hasNonNull("sourceURL")) return false;
    boolean changed = false;
    for (var field : row.properties()) {
      String name = field.getKey();
      JsonNode value = field.getValue();
      if (!validField(name, value)) return false;
      if (!name.equals("id") && !name.equals("hidden") && !value.isNull()) changed = true;
    }
    try {
      return changed && validDates(row);
    } catch (DateTimeParseException e) {
      return false;
    }
  }

  private static boolean validField(String name, JsonNode value) {
    String text = value.stringValue("");
    return switch (name) {
      case "id", "start", "end", "additionalDates" -> true;
      case "hidden", "verified" -> value.isNull() || value.isBoolean();
      case "main", "lineID" -> value.isNull() || !text.isBlank();
      case "timeOfDay" -> value.isNull() || TIMES.contains(text);
      case "kit" -> value.isNull() || KITS.contains(text);
      case "title" -> value.isNull() || validText(text, 60);
      case "sourceName", "accessLine" -> value.isNull() || validText(text, 80);
      case "place" -> value.isNull() || validText(text, 100);
      case "weather" -> value.isNull() || validText(text, 120);
      case "intro" -> value.isNull() || validText(text, 300);
      case "sourceURL", "placeURL" -> value.isNull() || validLink(text);
      default -> false;
    };
  }

  private static boolean validText(String text, int limit) {
    return !text.isBlank() && GRAPHEME.matcher(text).results().limit(limit + 1).count() <= limit;
  }

  private static boolean validLink(String text) {
    if (!validText(text, 2048)) return false;
    try {
      URI link = new URI(text);
      return link.getHost() != null
          && ("https".equalsIgnoreCase(link.getScheme())
              || "http".equalsIgnoreCase(link.getScheme()));
    } catch (URISyntaxException e) {
      return false;
    }
  }

  private static boolean validDates(JsonNode row) {
    LocalDate end = null;
    if (row.hasNonNull("start") || row.hasNonNull("end")) {
      var start = day(row.path("start"));
      end = day(row.path("end"));
      if (end.isBefore(start) || ChronoUnit.DAYS.between(start, end) >= 366) return false;
    }
    if (!row.hasNonNull("additionalDates")) return true;
    var extra = row.get("additionalDates");
    if (!extra.isArray() || extra.size() > 60) return false;
    var seen = new HashSet<LocalDate>();
    for (var value : extra) {
      var date = day(value);
      if (!seen.add(date) || (end != null && !date.isAfter(end))) return false;
    }
    return true;
  }

  private static LocalDate day(JsonNode value) {
    String text = value.stringValue("");
    if (text.length() != 10 || text.startsWith("0000")) {
      throw new DateTimeParseException("Expected yyyy-MM-dd", text, 0);
    }
    return LocalDate.parse(text);
  }

  private EventChanges() {}
}
