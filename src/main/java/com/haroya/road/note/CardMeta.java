package com.haroya.road.note;

import com.haroya.road.common.BannedWords;
import com.haroya.road.moderation.api.TextPolicy;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.random.RandomGenerator;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

record CardMeta(
    String kind,
    String setLabel,
    List<String> stationIds,
    boolean showPhotos,
    @Nullable String message,
    UUID requestId,
    Instant requested,
    @Nullable YearMonth writtenMonth) {
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(
              DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
              DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();
  private static final Set<String> FIELDS =
      Set.of(
          "requestId",
          "kind",
          "setLabel",
          "stationIds",
          "between",
          "datePrecision",
          "publishAt",
          "showPhotos",
          "message",
          "backPhotoCount",
          "writtenMonth");

  static final class InvalidRequestId extends IllegalArgumentException {}

  private static final Pattern REQUEST_ID =
      Pattern.compile("(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
  private static final Pattern STATION =
      Pattern.compile("s[0-9]{6}|(?=[a-z0-9-]{1,32}$)[a-z][a-z0-9]*(?:-[a-z0-9]+)+");

  static CardMeta parse(byte[] bytes, int backCount) {
    try {
      JsonNode meta = JSON.readTree(bytes);
      if (!meta.isObject()
          || !FIELDS.containsAll(meta.propertyNames())
          || meta.propertyStream().anyMatch(field -> field.getValue().isNull())
          || !"none".equals(meta.path("datePrecision").stringValue())) {
        throw new IllegalArgumentException("invalid card fields");
      }
      String kind = meta.path("kind").stringValue();
      List<String> ids = places(kind, meta.path("stationIds"), meta.path("between").booleanValue());
      boolean photos = meta.path("showPhotos").booleanValue();
      JsonNode count = meta.path("backPhotoCount");
      if (count.isMissingNode()
          ? backCount != 0
          : !photos || !count.isInt() || count.intValue() != backCount) {
        throw new IllegalArgumentException("invalid back photos");
      }
      String label =
          TextPolicy.SINGLE_LINE
              .normalize(meta.path("setLabel").stringValue(), 100)
              .filter(s -> !s.isEmpty())
              .orElseThrow(IllegalArgumentException::new);
      String message =
          meta.has("message")
              ? TextPolicy.MULTILINE_LF
                  .normalize(meta.get("message").stringValue(), 100)
                  .orElseThrow(IllegalArgumentException::new)
              : null;
      BannedWords.reject(label);
      if (message != null) BannedWords.reject(message);
      JsonNode id = meta.path("requestId");
      if (!id.isString() || !REQUEST_ID.matcher(id.stringValue()).matches())
        throw new InvalidRequestId();
      return new CardMeta(
          kind,
          label,
          ids,
          photos,
          message,
          UUID.fromString(id.stringValue()),
          Instant.parse(meta.path("publishAt").stringValue()),
          writtenMonth(kind, meta));
    } catch (JacksonException | DateTimeException e) {
      throw new IllegalArgumentException("invalid card metadata");
    }
  }

  private static List<String> places(String kind, JsonNode stations, boolean between) {
    int count = stations.size();
    boolean valid =
        switch (kind) {
          case "station", "quest", "flags", "extreme" -> count == 1;
          case "line" -> count <= 1;
          case "story", "destination" -> count == 1 || count == 2;
          case "day", "trip", "month", "japan", "winter", "pref", "thirdSector" -> count == 0;
          default -> false;
        };
    if (!stations.isArray() || !valid || between != (count == 2)) {
      throw new IllegalArgumentException("invalid card place");
    }
    var ids = new ArrayList<String>();
    for (JsonNode station : stations) {
      String id = station.stringValue();
      if (id == null || !STATION.matcher(id).matches() || ids.contains(id)) {
        throw new IllegalArgumentException("invalid station");
      }
      ids.add(id);
    }
    return List.copyOf(ids);
  }

  private static @Nullable YearMonth writtenMonth(String kind, JsonNode meta) {
    if (!meta.has("writtenMonth")) return null;
    String value = meta.get("writtenMonth").stringValue();
    YearMonth month = YearMonth.parse(value);
    if (!kind.equals("station") || value.length() != 7 || month.getYear() < 1)
      throw new IllegalArgumentException("invalid writtenMonth");
    return month;
  }

  Instant publishAt(Clock clock, RandomGenerator random) {
    if (kind.equals("station")) return CardPublication.choosePublishAt(clock, writtenMonth, random);
    ZoneId tokyo = ZoneId.of("Asia/Tokyo");
    Instant midnight =
        LocalDate.now(clock.withZone(tokyo)).plusDays(1).atStartOfDay(tokyo).toInstant();
    if (!midnight.equals(requested)) {
      throw new IllegalArgumentException("invalid general card date");
    }
    return midnight;
  }
}
