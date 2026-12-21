package com.haroya.road.season;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SeasonTest {
  private static final Quest LINE =
      new Quest("line", "小田急線に乗る", null, "rideLine", "小田急電鉄/小田原線", null);
  private static final Quest STATION =
      new Quest("station", "東京駅で降りる", null, "visitStation", "東京", null);
  private static final Quest COUNT = new Quest("ten", "10駅で降りる", null, "visitStations", null, 10);

  @Test
  void rejectsEmptySettingsOrAnySizeOtherThanThree() {
    assertThatThrownBy(() -> new Season("2026-11", List.of(), List.of(LINE, STATION, COUNT)))
        .isInstanceOf(IllegalStateException.class);
    invalid();
    invalid(LINE, STATION);
    invalid(LINE, STATION, COUNT, new Quest("jr", "JR東日本に乗る", null, "rideOperator", "JR東日本", null));
  }

  @Test
  void rejectsDuplicateOrBlankIdsAndRepeatedObjectives() {
    invalid(LINE, STATION, new Quest("line", "100km乗る", null, "distance", null, 100));
    invalid(LINE, STATION, new Quest(" ", "100km乗る", null, "distance", null, 100));
    invalid(LINE, COUNT, new Quest("five", "5駅で降りる", null, "visitStations", null, 5));
  }

  @Test
  void acceptsAllSixKindsWithTheirRequiredGoal() {
    assertThatCode(() -> season("2026-11", LINE, STATION, COUNT)).doesNotThrowAnyException();
    assertThatCode(
            () ->
                season(
                    "2027-01",
                    new Quest("jr", "JR東日本に乗る", null, "rideOperator", "JR東日本", null),
                    new Quest("tokyo", "東京都で降りる", null, "visitPrefecture", "東京都", null),
                    new Quest("distance", "100km乗る", null, "distance", null, 100)))
        .doesNotThrowAnyException();
  }

  @Test
  void rejectsUnknownKindsAndInvalidGoals() {
    invalid(LINE, STATION, new Quest("x", "title", null, "unknown", "東京", null));
    invalid(LINE, STATION, new Quest("x", "title", null, "rideOperator", " ", null));
    invalid(LINE, STATION, new Quest("x", "title", null, "rideOperator", "JR東日本", 10));
    invalid(LINE, STATION, new Quest("x", "title", null, "distance", null, 0));
    invalid(LINE, STATION, new Quest("x", "title", null, "distance", null, null));
    invalid(LINE, STATION, new Quest("x", "title", null, "visitStations", "東京", 10));
    invalid(LINE, STATION, new Quest("x", " ", null, "distance", null, 10));
  }

  @ParameterizedTest
  @ValueSource(strings = {"2026-12", "2027-01"})
  void rejectsStationCountInBothMonthsOverlappingWinter(String month) {
    assertThatThrownBy(() -> season(month, LINE, STATION, COUNT))
        .isInstanceOf(IllegalStateException.class);
  }

  private static void invalid(Quest... quests) {
    assertThatThrownBy(() -> season("2026-11", quests)).isInstanceOf(IllegalStateException.class);
  }

  private static Season season(String month, Quest... quests) {
    return new Season(month, List.of("stations"), List.of(quests));
  }
}
