package com.haroya.road.record;

import com.haroya.road.record.api.PublicRecords.Journey;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

record RecordSnapshot(List<String> ridden, List<String> visited, List<Journey> journeys) {
  private static final int MAX_RIDDEN = 12_000;
  private static final int MAX_VISITED = 10_000;
  private static final String SLUG = "(?=[a-z0-9-]{1,32}(?:\\||$))[a-z][a-z0-9]*(?:-[a-z0-9]+)+";
  private static final Pattern STATION = Pattern.compile("(?:s[0-9]{6}|" + SLUG + ")");
  private static final Pattern HOP =
      Pattern.compile("(?:[0-9a-f]{10}|" + SLUG + ")\\|" + STATION + "\\|" + STATION);
  private static final ZoneOffset SERVICE_DAY_OFFSET = ZoneOffset.ofHours(9 - 3);

  static RecordSnapshot from(JsonNode request, Instant now) {
    return new RecordSnapshot(
        keys(request.path("ridden"), HOP, MAX_RIDDEN),
        keys(request.path("visited"), STATION, MAX_VISITED),
        journeys(request.path("journeys"), LocalDate.ofInstant(now, SERVICE_DAY_OFFSET)));
  }

  private static List<String> keys(JsonNode values, Pattern pattern, int limit) {
    if (!values.isArray() || values.size() > limit) {
      throw RecordError.INVALID.exception();
    }
    var distinct = new LinkedHashSet<String>();
    for (JsonNode item : values) {
      if (!item.isString() || !pattern.matcher(item.asString()).matches()) {
        throw RecordError.INVALID.exception();
      }
      distinct.add(item.asString());
    }
    return List.copyOf(distinct);
  }

  private static List<Journey> journeys(JsonNode entries, LocalDate today) {
    if (entries.isMissingNode()) return List.of();
    if (!entries.isArray()) throw RecordError.INVALID.exception();
    var days = new TreeSet<LocalDate>(Comparator.reverseOrder());
    for (JsonNode entry : entries) {
      JsonNode value = entry.path("day");
      if (!value.isString() || value.asString().length() != 10) {
        throw RecordError.INVALID.exception();
      }
      try {
        LocalDate day = LocalDate.parse(value.asString());
        if (day.getYear() < 1 || day.isAfter(today)) throw RecordError.INVALID.exception();
        days.add(day);
      } catch (DateTimeParseException e) {
        throw RecordError.INVALID.exception();
      }
    }
    return days.stream().map(day -> new Journey(day.toString())).toList();
  }
}
