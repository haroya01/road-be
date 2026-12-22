package com.haroya.road.flag;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.flag.Alight.Validation;
import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class AlightTest {
  private static final Instant NOW = Instant.ofEpochMilli(1000);
  private static final String PIER = "miyajima-pier";
  private static final String LINE = "jr-miyajima";
  private static final String RIDE = "a87da410-c9b7-401e-88da-afddae9103ed";
  private static Map<String, Station> stations;

  @BeforeAll
  static void load() throws IOException {
    stations = Station.load();
  }

  private static Validation check(Alight input) {
    return Alight.validate(input, stations, NOW);
  }

  @Test
  void requiresVerifiedAlight() {
    assertThat(check(null)).isEqualTo(Validation.MISSING);
    assertThat(check(new Alight(PIER, LINE, RIDE, 1, false))).isEqualTo(Validation.UNVERIFIED);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = "missing")
  void stationMustExist(String station) {
    assertThat(check(new Alight(station, LINE, RIDE, 1, true)))
        .isEqualTo(Validation.UNKNOWN_STATION);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = "1e5c54c3fe")
  void lineMustServeThisStation(String line) {
    assertThat(check(new Alight(PIER, line, RIDE, 1, true))).isEqualTo(Validation.WRONG_LINE);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {
        "1-1-1-1-1",
        " " + RIDE,
        "g87da410-c9b7-401e-88da-afddae9103ed",
        "a87da410c9b7401e88daafddae9103ed"
      })
  void requiresCanonicalUuid(String ride) {
    assertThat(check(new Alight(PIER, LINE, ride, 1, true))).isEqualTo(Validation.INVALID_RIDE);
  }

  @Test
  void acceptsUnixMillisThroughClockToleranceAndBothUuidCases() {
    assertThat(check(new Alight(PIER, LINE, RIDE, 1, true))).isEqualTo(Validation.VALID);
    assertThat(
            check(
                new Alight(
                    "s002914", "f22aa0a398", RIDE.toUpperCase(java.util.Locale.ROOT), 1000, true)))
        .isEqualTo(Validation.VALID);
    assertThat(check(new Alight(PIER, LINE, RIDE, 61000, true))).isEqualTo(Validation.VALID);
    assertThat(check(new Alight(PIER, LINE, RIDE, 61001, true))).isEqualTo(Validation.FUTURE_TIME);
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1, Long.MIN_VALUE})
  void rejectsNonPositiveTime(long time) {
    assertThat(check(new Alight(PIER, LINE, RIDE, time, true)))
        .isEqualTo(Validation.NON_POSITIVE_TIME);
  }
}
