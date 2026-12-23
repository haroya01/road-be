package com.haroya.road.note;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.common.ApiException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class CardMetaTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-31T15:00:00Z"), ZoneOffset.UTC);
  static final String STATION =
      """
      {"requestId":"%s","kind":"station","setLabel":"駅","stationIds":["s000001"],"between":false,
       "datePrecision":"none","publishAt":"2027-01-01T15:00:00Z","showPhotos":false}
      """
          .formatted(UUID.randomUUID())
          .strip();

  private static CardMeta parse(String json) {
    return CardMeta.parse(json.getBytes(UTF_8), 0);
  }

  static String with(String fields) {
    return STATION.replace("}", "," + fields + "}");
  }

  private static String card(String kind, String ids, boolean between) {
    return STATION
        .replace("\"station\"", "\"" + kind + "\"")
        .replace("\"s000001\"", ids)
        .replace("\"between\":false", "\"between\":" + between);
  }

  @Test
  void stationUsesReceiptMonthUnlessWrittenMonthWasSent() {
    CardMeta card = parse(STATION);
    assertThat(card.kind()).isEqualTo("station");
    assertThat(card.stationIds()).containsExactly("s000001");
    assertThat(card.message()).isNull();
    assertThat(card.showPhotos()).isFalse();
    Instant february = Instant.parse("2027-01-31T15:00:00Z");
    assertThat(card.publishAt(CLOCK, new Random(19)))
        .isBetween(february, Instant.parse("2027-02-28T14:59:59.999Z"));
    assertThat(parse(with("\"writtenMonth\":\"2026-12\"")).publishAt(CLOCK, new Random(19)))
        .isAfter(CLOCK.instant())
        .isBefore(february);
  }

  @ParameterizedTest
  @ValueSource(strings = {"2027-02", "2026-13", "2026-12-01", "0000-01", "2026-1"})
  void rejectsInvalidOrFutureMonth(String month) {
    invalid(with("\"writtenMonth\":\"" + month + "\""));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "line|''",
        "line|\"s000001\"",
        "day|''",
        "trip|''",
        "month|''",
        "japan|''",
        "winter|''",
        "pref|''",
        "thirdSector|''",
        "extreme|\"s000001\"",
        "flags|\"s000001\"",
        "quest|\"s000001\"",
        "story|\"s000001\"",
        "story|\"s000002\",\"s000001\"",
        "destination|\"miyajima-pier\",\"miyajimaguchi-pier\""
      })
  void generalCardsKeepPlaceOrderAndUseNextTokyoMidnight(String kind, String ids) {
    CardMeta card = parse(card(kind, ids, ids.contains(",")));
    assertThat(card.kind()).isEqualTo(kind);
    assertThat(card.publishAt(CLOCK, new Random(19)))
        .isEqualTo(Instant.parse("2027-01-01T15:00:00Z"));
    assertThat(String.join(",", card.stationIds())).isEqualTo(ids.replace("\"", ""));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "photo",
        "stamp",
        "festival",
        "himitsu",
        "station:s000001:1234",
        "stationNote",
        "unknown",
        ""
      })
  void rejectsUnavailableKindsAndLocalKeys(String kind) {
    invalid(card(kind, "\"s000001\"", false));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "station|''|false",
        "station|\"s000001\"|true",
        "station|\"s000001\",\"s000002\"|true",
        "station|\" \"|false",
        "station|1|false",
        "station|null|false",
        "line|\"s000001\",\"s000002\"|true",
        "month|\"s000001\"|false",
        "quest|''|false",
        "story|''|false",
        "story|\"s000001\",\"s000001\"|true",
        "story|\"s000001\",\"s000002\"|false",
        "story|\"s000001\"|true",
        "story|\"s000001\",\"s000002\",\"s000003\"|false"
      })
  void rejectsInvalidPlaces(String kind, String ids, boolean between) {
    invalid(card(kind, ids, between));
  }

  @Test
  void rejectsWrittenMonthOrWrongMidnightForGeneralCards() {
    invalid(with("\"writtenMonth\":\"2026-12\"").replace("\"station\"", "\"quest\""));
    invalid(card("month", "", false).replace("15:00:00", "15:00:01"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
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
        "writtenMonth"
      })
  void rejectsExplicitNullFields(String field) {
    var json = JSON.readTree(STATION).asObject();
    json.putNull(field);
    invalid(json.toString());
  }

  @Test
  void rejectsNonIntegerCountsAndNonObjectMetadata() {
    invalid(with("\"backPhotoCount\":0.1"));
    invalid(with("\"backPhotoCount\":\"0\""));
    invalid("[]");
    invalid("null");
    invalid("  ");
  }

  @Test
  void acceptsSingleLineLabelsUpToTheTextLimit() {
    String label = "駅".repeat(100);
    assertThat(parse(STATION.replace("駅", label)).setLabel()).isEqualTo(label);
    invalid(STATION.replace("駅", label + "駅"));
  }

  @Test
  void requiresTypedConsentAndPublicFields() {
    for (String field : JSON.readTree(STATION).propertyNames()) {
      var json = JSON.readTree(STATION).asObject();
      json.remove(field);
      invalid(json.toString());
    }
    invalid(STATION.replace("\"none\"", "\"day\""));
    invalid(STATION.replace("駅", " "));
    invalid(STATION.replace("駅", "a\\nb"));
    invalid(STATION.replace("false", "\"false\""));
    invalid(STATION.replace("2027-01-01T15:00:00Z", "bad"));
    invalid(with("\"message\":true"));
    invalid(with("\"showPhotos\":true"));
    invalid(with("\"showText\":false,\"message\":\"private\""));
    invalid(STATION + "{}");
    invalid("{");
  }

  @Test
  void messagePresenceSignalsTextConsentIndependentlyOfPhotos() {
    String family = "👩‍👩‍👦";
    String message = family.repeat(100);
    assertThat(parse(with("\"message\":\"" + message + "\"")).message()).isEqualTo(message);
    invalid(with("\"message\":\"" + message + family + "\""));
    invalid(with("\"message\":\"a\\u202Eb\""));
    assertThat(parse(with("\"message\":\"  é\\n\\n\\n駅  \"")).message()).isEqualTo("é\n\n駅");
    assertThat(parse(STATION.replace("showPhotos\":false", "showPhotos\":true")).message())
        .isNull();
  }

  @Test
  void namesBannedWordsInsteadOfAnInvalidCard() {
    assertThatThrownBy(() -> parse(with("\"message\":\"死ね\"")))
        .isInstanceOf(ApiException.class)
        .hasMessage("banned_words");
    assertThatThrownBy(() -> parse(STATION.replace("駅", "死ね")))
        .isInstanceOf(ApiException.class)
        .hasMessage("banned_words");
  }

  private static void invalid(String json) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> parse(json).publishAt(CLOCK, new Random(19)));
  }
}
