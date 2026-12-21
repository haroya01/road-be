package com.haroya.road.note;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.LongSummaryStatistics;
import java.util.Random;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CardPublicationTest {
  @ParameterizedTest
  @CsvSource({
    "2026-12-31T14:59:59.999Z, 2026-12-31T15:00:00Z, 2027-01-31T15:00:00Z",
    "2026-12-31T15:00:00Z,     2027-01-31T15:00:00Z, 2027-02-28T15:00:00Z",
    "2024-01-15T00:00:00Z,     2024-01-31T15:00:00Z, 2024-02-29T15:00:00Z"
  })
  void defaultsToTheReceiptMonthInTokyo(Instant received, Instant start, Instant end) {
    assertWindow(received, null, start, end);
  }

  @ParameterizedTest
  @CsvSource({
    "2026-12-31T15:00:00Z,        2027-01, 2027-01-31T15:00:00Z,     2027-02-28T15:00:00Z",
    "2027-01-12T01:02:03.456789Z, 2026-12, 2027-01-12T01:02:03.457Z, 2027-01-31T15:00:00Z",
    "2027-01-31T14:59:59.998Z,    2026-12, 2027-01-31T14:59:59.999Z, 2027-01-31T15:00:00Z",
    "2027-01-31T14:59:59.999Z,    2026-12, 2027-01-31T15:00:00Z,     2027-02-28T15:00:00Z",
    "2027-01-31T15:00:00Z,        2026-12, 2027-02-28T15:00:00Z,     2027-03-31T15:00:00Z",
    "2027-01-15T00:00:00Z,        2025-10, 2027-01-31T15:00:00Z,     2027-02-28T15:00:00Z"
  })
  void usesRemainingMillisecondsOrTheMonthAfterReceiptWhenExhausted(
      Instant received, YearMonth writtenMonth, Instant start, Instant end) {
    assertWindow(received, writtenMonth, start, end);
  }

  private static void assertWindow(
      Instant received, YearMonth writtenMonth, Instant start, Instant end) {
    Clock clock = Clock.fixed(received, ZoneOffset.UTC);
    long first = start.toEpochMilli();
    long limit = end.toEpochMilli();
    RandomGenerator random = mock(RandomGenerator.class);
    when(random.nextLong(first, limit)).thenReturn(first, limit - 1);

    assertThat(CardPublication.choosePublishAt(clock, writtenMonth, random)).isEqualTo(start);
    verify(random).nextLong(first, limit);
    verifyNoMoreInteractions(random);
    assertThat(CardPublication.choosePublishAt(clock, writtenMonth, random))
        .isEqualTo(end.minusMillis(1));
  }

  @Test
  void rejectsFutureWrittenMonthBeforeDrawing() {
    Clock clock = Clock.fixed(Instant.parse("2026-12-31T14:59:59.999Z"), ZoneOffset.UTC);
    RandomGenerator random = mock(RandomGenerator.class);

    assertThatThrownBy(() -> CardPublication.choosePublishAt(clock, YearMonth.of(2027, 1), random))
        .isInstanceOf(IllegalArgumentException.class);
    verifyNoInteractions(random);
  }

  @Test
  void reproducesTheSameDrawFromTheSameSeed() {
    Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
    YearMonth month = YearMonth.of(2026, 12);
    assertThat(CardPublication.choosePublishAt(clock, month, new Random(19)))
        .isEqualTo(CardPublication.choosePublishAt(clock, month, new Random(19)));
  }

  @Test
  void samplesAcrossTheEntireMonthAtMillisecondPrecision() {
    Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
    RandomGenerator random = new Random(19);
    LongSummaryStatistics samples = new LongSummaryStatistics();
    for (int i = 0; i < 20_000; i++) {
      Instant chosen = CardPublication.choosePublishAt(clock, null, random);
      assertThat(chosen.getNano() % 1_000_000).isZero();
      samples.accept(chosen.toEpochMilli());
    }

    Instant start = Instant.parse("2026-12-31T15:00:00Z");
    Instant end = Instant.parse("2027-01-31T15:00:00Z");
    assertThat(Instant.ofEpochMilli(samples.getMin())).isBetween(start, start.plusSeconds(3600));
    assertThat(Instant.ofEpochMilli(samples.getMax()))
        .isAfterOrEqualTo(end.minusSeconds(3600))
        .isBefore(end);
  }
}
