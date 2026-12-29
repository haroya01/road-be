package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class LineDelaysTest {
  static final Instant START = Instant.parse("2026-12-21T14:58:00Z");
  private static final String INNER = "odpt.RailDirection:InnerLoop";
  private static final String OUTER = "odpt.RailDirection:OuterLoop";
  private final LineDelays delays = new LineDelays();

  static List<TrainBoard.Train> trains(Instant at, String direction, Integer... seconds) {
    return trains(at, 120, direction, seconds);
  }

  private static List<TrainBoard.Train> trains(
      Instant at, int lifetime, String direction, Integer... seconds) {
    var rows = new ArrayList<TrainBoard.Train>();
    for (int i = 0; i < seconds.length; i++) {
      String day = at.atZone(ZoneId.of("Asia/Tokyo")).minusHours(3).toLocalDate().toString();
      rows.add(
          new TrainBoard.Train(
              "72d0b41dc2",
              "T" + i,
              "s" + i,
              null,
              null,
              null,
              "JR-East",
              "odptTrain",
              day,
              at,
              "nearStation",
              seconds[i],
              "run",
              at,
              at.plusSeconds(lifetime),
              "odpt.Railway:JR-East.Yamanote",
              direction,
              List.of(),
              null,
              null,
              null));
    }
    return rows;
  }

  static TrainBoard.Batch batch(Instant at, List<TrainBoard.Train> rows) {
    return new TrainBoard.Batch(at, at.plusSeconds(120), 60, false, rows, Map.of());
  }

  private LineDelays.Estimate sample(int minute, Integer... seconds) {
    Instant at = START.plusSeconds(60L * minute);
    return delays.update(batch(at, trains(at, INNER, seconds))).getFirst();
  }

  @Test
  void yamanoteRequiresTwoSeparateIssues() {
    for (int minute = 0; minute < 2; minute++) {
      var at = START.plusSeconds(60L * minute);
      var rows = trains(at, INNER, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 60);
      rows.addAll(
          trains(at, OUTER, 600, 600, 660, 660, 720, 720, 720, 780, 840, 900, 900, 900, 960));
      var estimates = delays.update(batch(at, rows));
      assertThat(estimates).hasSize(2);
      for (var e : estimates) {
        boolean inner = INNER.equals(e.railDirection());
        assertThat(e.trainCount()).isEqualTo(13);
        assertThat(e.medianSeconds()).isEqualTo(inner ? 0d : 720d);
        assertThat(e.q25Seconds()).isEqualTo(inner ? 0 : 660);
        assertThat(e.q75Seconds()).isEqualTo(inner ? 0 : 900);
        assertThat(e.p90Seconds()).isEqualTo(inner ? 0 : 900);
        assertThat(e.delayedRatio()).isEqualTo(inner ? 0d : 1d);
        assertThat(e.status()).isEqualTo(minute == 0 ? "unknown" : inner ? "normal" : "delayed");
        assertThat(e.trend()).isEqualTo("unknown");
      }
    }
    assertThat(delays.current(START.plusSeconds(180))).isEmpty();
  }

  @Test
  void qualityAndNearestRank() {
    assertThat(sample(0, 0, 60, 0, 0).reason()).isEqualTo("tooFewTrains");
    var incomplete = sample(1, 0, 60, 180, 240, 240, null, null);
    assertThat(incomplete.reason()).isEqualTo("lowCoverage");
    assertThat(incomplete.medianSeconds()).isNull();
    var exact = sample(2, 0, 0, 0, 179, 180, 180, 180, 180, null, null);
    assertThat(exact.medianSeconds()).isEqualTo(179.5);
    assertThat(exact.delayedRatio()).isEqualTo(.5);
    assertThat(sample(3, 0, 0, 0, 0, 86400).status()).isEqualTo("variable");
    assertThat(sample(4, 0, 0, 0, 0, 86400).medianSeconds()).isZero();
    assertThat(sample(5, 0, 0, 0, 0, 0, 0, 0, 0, 0, 86400).p90Seconds()).isZero();
    assertThat(sample(6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 86400).status()).isEqualTo("normal");
  }

  @ParameterizedTest
  @CsvSource({"179,179,normal", "179,180,variable", "179,181,delayed", "180,180,delayed"})
  void theMedianAndDelayedRatioMustBothReachTheThreshold(int low, int high, String status) {
    var first = sample(0, low, low, low, high, high, high);
    assertThat(first.status()).isEqualTo("unknown");
    var confirmed = sample(1, low, low, low, high, high, high);
    assertThat(confirmed.status()).isEqualTo(status);
    assertThat(confirmed.maxSeconds()).isEqualTo(high);
    assertThat(confirmed.medianSeconds()).isEqualTo((low + high) / 2d);
  }

  @Test
  void rejectsDuplicatesAndSingleLocation() {
    var rows = trains(START, INNER, 0, 0, 0, 0, 0);
    rows.add(rows.getFirst());
    var e = delays.update(batch(START, rows)).getFirst();
    assertThat(e.trainCount()).isEqualTo(5);
    assertThat(delays.update(batch(START, rows))).isEmpty();
    var near = trains(START, INNER, 0, 0, 0, 0, 0);
    near.replaceAll(
        row ->
            new TrainBoard.Train(
                row.line(),
                row.number(),
                "s1",
                null,
                null,
                null,
                row.operator(),
                row.sourceKind(),
                row.serviceDay(),
                START,
                "nearStation",
                0,
                "run",
                START,
                START.plusSeconds(120),
                row.railway(),
                INNER,
                List.of(),
                null,
                null,
                null));
    assertThat(new LineDelays().update(batch(START, near)).getFirst().reason())
        .isEqualTo("limitedArea");
    assertThat(
            new LineDelays()
                .update(batch(START, trains(START, null, 0, 0, 0, 0, 0)))
                .getFirst()
                .reason())
        .isEqualTo("unknownDirection");
  }

  @ParameterizedTest
  @CsvSource({"60,180,worsening", "180,60,recovering", "60,60,steady"})
  void sameRunsAcrossMidnight(int before, int after, String trend) {
    for (int i = 0; i < 5; i++) {
      int value = i < 2 ? before : after;
      var e = sample(i, value, value, value, 0, 0);
      assertThat(e.trend()).isEqualTo(i < 4 ? "unknown" : trend);
    }
    assertThat(sample(7, after, after, after, 0, 0).trend()).isEqualTo("unknown");
    assertThat(sample(178, 180, 180, 180, 180, 180).status()).isEqualTo("unknown");
    for (int i = 179; i <= 182; i++)
      assertThat(sample(i, 180, 180, 180, 180, 180).trend()).isEqualTo("unknown");
  }

  @Test
  void repeatKeepsTrendUntilExpiryAndLossBreaksContinuity() {
    for (int i = 0; i < 5; i++) sample(i, 0, 0, 0, 0, 0);
    assertThat(delays.current(START.plusSeconds(240)).getFirst().trend()).isEqualTo("steady");
    assertThat(
            delays.update(
                batch(
                    START.plusSeconds(300), trains(START.plusSeconds(240), INNER, 0, 0, 0, 0, 0))))
        .isEmpty();
    assertThat(delays.current(START.plusSeconds(300)).getFirst().trend()).isEqualTo("steady");
    assertThat(delays.current(START.plusSeconds(360))).isEmpty();
    for (int i = 7; i <= 11; i++) {
      var e = i == 9 ? sample(i, 0, 0, 0, 0, 0) : sample(i, 0, 0, 0, 0, 0, 0, 0, 0);
      assertThat(e.trend()).isEqualTo("unknown");
    }
  }

  @Test
  void inferOnlyUnambiguousTravel() {
    String line = "8bc738b932";
    String forward = TrainRoute.direction(line, "s003565", "s003667");
    assertThat(forward)
        .startsWith("toward:")
        .isEqualTo(TrainRoute.direction(line, "s003667", "s003724"));
    assertThat(TrainRoute.direction(line, "s003667", "s003565")).isNotEqualTo(forward);
    assertThat(TrainRoute.direction(line, "s003565", null)).isNull();
    assertThat(TrainRoute.direction("72d0b41dc2", "s003922", "s003991")).isNull();
  }

  @Test
  void partialRepeatCannotCountAsNewSamples() {
    sample(0, 0, 0, 0, 0, 0);
    var at = START.plusSeconds(60);
    var rows = trains(START, INNER, 0, 0, 0, 0, 0);
    rows.set(0, trains(at, INNER, 180).getFirst());
    var e = delays.update(batch(at, rows)).getFirst();
    assertThat(e.status()).isEqualTo("unknown");
    assertThat(e.delayCount()).isEqualTo(5);
    assertThat(e.medianSeconds()).isZero();
    assertThat(e.reason()).isNull();
  }

  @Test
  void failureAndIncompleteBatchResetStatus() {
    sample(0, 0, 0, 0, 0, 0);
    var at = START.plusSeconds(60);
    var rows = trains(at, INNER, 0, 0, 0, 0, 0);
    var e =
        delays
            .update(
                new TrainBoard.Batch(at, at.plusSeconds(120), 60, false, rows, Map.of("limit", 1)))
            .getFirst();
    assertThat(e.reason()).isEqualTo("incomplete");
    assertThat(e.medianSeconds()).isNull();
    assertThat(sample(2, 0, 0, 0, 0, 0).status()).isEqualTo("unknown");
  }

  @Test
  void aConflictForOneRunCannotChangeTheDistribution() {
    var rows = trains(START, INNER, 0, 0, 0, 0, 0);
    rows.add(trains(START, INNER, 86400).getFirst());
    var estimate = delays.update(batch(START, rows)).getFirst();
    assertThat(estimate.delayCount()).isEqualTo(4);
    assertThat(estimate.medianSeconds()).isNull();
  }

  @Test
  void twentyPercentagePointsAndTwoMinutesAreBothRequired() {
    for (int minute = 0; minute < 5; minute++) {
      int value = minute < 2 ? 0 : 120;
      var estimate = sample(minute, value, value, value, value, minute < 2 ? 60 : 180);
      if (minute == 4) assertThat(estimate.trend()).isEqualTo("worsening");
    }
    for (int minute = 5; minute < 10; minute++) {
      int value = minute < 7 ? 0 : 119;
      var estimate = sample(minute, value, value, value, value, minute < 7 ? 60 : 180);
      if (minute == 9) assertThat(estimate.trend()).isEqualTo("steady");
    }
  }

  @Test
  void unknownProviderDirectionNeverBecomesAHistoryKey() {
    var e = delays.update(batch(START, trains(START, "?", 0, 0, 0, 0, 0))).getFirst();
    assertThat(e.railDirection()).isNull();
    assertThat(e.reason()).isEqualTo("unknownDirection");
  }

  private LineDelays.Estimate issue(int second, int delay) {
    Instant at = START.plusSeconds(second);
    return delays
        .update(batch(at, trains(at, INNER, delay, delay, delay, delay, delay)))
        .getFirst();
  }

  @ParameterizedTest
  @ValueSource(ints = {60, 70, 119})
  void lateButValidRows(int age) {
    var rows = trains(START, INNER, 0, 0, 0, 0, 0);
    assertThat(delays.update(batch(START.plusSeconds(age), rows))).hasSize(1);
    assertThat(delays.current(START.plusSeconds(119))).hasSize(1);
    assertThat(delays.current(START.plusSeconds(120))).isEmpty();
    assertThat(new LineDelays().update(batch(START.plusSeconds(120), rows))).isEmpty();
  }

  @Test
  void feedArrivingNinetySecondsLateLastsUntilTheNextMinute() {
    var rows = trains(START, FeedTime.TRAIN_LIFETIME, INNER, 0, 0, 0, 0, 0);
    delays.update(batch(START.plusSeconds(88), rows));
    assertThat(delays.current(START.plusSeconds(158))).hasSize(1);
    assertThat(delays.current(START.plusSeconds(180))).isEmpty();
  }

  @Test
  void repeatingFirstIssueDoesNotConfirmOrExtendIt() {
    var first = issue(0, 180);
    var rows = trains(START, INNER, 0, 0, 0, 0, 0);
    assertThat(delays.update(batch(START.plusSeconds(60), rows))).isEmpty();
    assertThat(delays.current(START.plusSeconds(119))).containsExactly(first);
    assertThat(first.status()).isEqualTo("unknown");
    assertThat(issue(120, 180).status()).isEqualTo("delayed");
  }

  @Test
  void olderIssueDoesNotDisplaceNewerEstimateOrResetConfirmation() {
    issue(0, 180);
    var latest = issue(60, 180);
    var at = START.plusSeconds(59);
    assertThat(delays.update(batch(START.plusSeconds(90), trains(at, INNER, 0, 0, 0, 0, 0))))
        .isEmpty();
    assertThat(delays.current(START.plusSeconds(90))).containsExactly(latest);
    assertThat(issue(120, 180).status()).isEqualTo("delayed");
  }

  @Test
  void shortIntervalsConfirmStatusButCannotMoveTrendComparisonEarlier() {
    issue(0, 0);
    assertThat(issue(57, 0).status()).isEqualTo("normal");
    assertThat(issue(115, 0).status()).isEqualTo("normal");
    assertThat(issue(174, 0).status()).isEqualTo("normal");
    assertThat(issue(231, 0).trend()).isEqualTo("steady");
  }

  @Test
  void irregularIssuesIncludeThe150SecondBoundary() {
    issue(0, 0);
    issue(45, 0);
    issue(120, 0);
    assertThat(issue(180, 180).trend()).isEqualTo("unknown");
    assertThat(issue(270, 180).trend()).isEqualTo("worsening");
  }

  @Test
  void trendUsesTheNearestThreeMinuteIssueRatherThanThreeSteps() {
    issue(0, 0);
    issue(45, 0);
    issue(90, 180);
    assertThat(issue(135, 180).trend()).isEqualTo("unknown");
    assertThat(issue(180, 180).trend()).isEqualTo("unknown");
    assertThat(issue(225, 180).trend()).isEqualTo("worsening");
  }

  @Test
  void trendCanUseTwoNinetySecondIntervals() {
    issue(0, 180);
    issue(90, 180);
    assertThat(issue(180, 0).trend()).isEqualTo("unknown");
    assertThat(issue(270, 0).trend()).isEqualTo("recovering");
  }

  @ParameterizedTest
  @CsvSource({"120,normal", "180,normal", "300,normal", "301,unknown"})
  void sparseDemandCanConfirmStatusWithoutRevivingExpiredObservations(int gap, String status) {
    issue(0, 0);
    delays.expire(START.plusSeconds(120));
    assertThat(delays.current(START.plusSeconds(120))).isEmpty();
    assertThat(issue(gap, 0).status()).isEqualTo(status);
    assertThat(issue(gap + 60, 0).trend()).isEqualTo("unknown");
  }

  @Test
  void halfOfTheRunsIsInsufficientButTheirOwnTimestampsCount() {
    var rows = trains(START, INNER, 0, 0, 0, 0, 0, 0);
    rows.set(0, trains(START.plusSeconds(30), INNER, 0).getFirst());
    delays.update(batch(START.plusSeconds(40), rows));
    var next = trains(START.plusSeconds(50), INNER, 0, 0, 0, 0, 0, 0);
    for (int i = 0; i < 3; i++) rows.set(i, next.get(i));
    var half = delays.update(batch(START.plusSeconds(60), rows)).getFirst();
    assertThat(half.delayCount()).isEqualTo(6);
    assertThat(half.status()).isEqualTo("unknown");
    var mixed = trains(START.plusSeconds(45), INNER, 0, 0, 0, 0, 0, 0);
    mixed.set(0, trains(START.plusSeconds(80), INNER, 0).getFirst());
    mixed.set(1, next.get(1));
    mixed.set(2, next.get(2));
    var majority = delays.update(batch(START.plusSeconds(90), mixed)).getFirst();
    assertThat(majority.delayCount()).isEqualTo(6);
    assertThat(majority.status()).isEqualTo("normal");
  }

  @Test
  void minorityDoesNotEraseConfirmedStatusOrConfirmANewCandidate() {
    issue(0, 0);
    issue(60, 0);
    var at = START.plusSeconds(100);
    var rows = trains(START.plusSeconds(60), INNER, 0, 0, 0, 0, 0);
    rows.set(0, trains(at, INNER, 0).getFirst());
    var e = delays.update(batch(at, rows)).getFirst();
    assertThat(e.status()).isEqualTo("normal");
    assertThat(e.validUntil()).isEqualTo(START.plusSeconds(180));
    assertThat(delays.current(START.plusSeconds(180))).isEmpty();
  }

  @Test
  void continuityStartsAtSelectedFrameNotAtOldestRetainedFrame() {
    var few = trains(START, INNER, 0, 0, 0, 0, 0);
    delays.update(batch(START, few));
    for (int second : new int[] {45, 90, 135, 180, 225, 270}) {
      var at = START.plusSeconds(second);
      var e = delays.update(batch(at, trains(at, INNER, 0, 0, 0, 0, 0, 0, 0, 0))).getFirst();
      if (second == 225) assertThat(e.trend()).isEqualTo("steady");
    }
  }

  @Test
  void expiredReplayDoesNotRemoveStatusEvidence() {
    issue(0, 180);
    var rows = trains(START, INNER, 180, 180, 180, 180, 180);
    assertThat(delays.update(batch(START.plusSeconds(120), rows))).isEmpty();
    assertThat(delays.current(START.plusSeconds(120))).isEmpty();
    assertThat(issue(180, 180).status()).isEqualTo("delayed");
  }

  @Test
  void expiredOlderIssueCannotRemoveStillValidEstimate() {
    issue(0, 180);
    var fresh = issue(60, 180);
    var now = START.plusSeconds(130);
    assertThat(delays.update(batch(now, trains(START, INNER, 0, 0, 0, 0, 0)))).isEmpty();
    assertThat(delays.current(now)).containsExactly(fresh);
  }

  @ParameterizedTest
  @CsvSource({"240,steady", "241,unknown"})
  void upperTrendBoundary(int second, String trend) {
    issue(0, 0);
    issue(100, 0);
    issue(140, 0);
    assertThat(issue(second, 0).trend()).isEqualTo("unknown");
    assertThat(issue(340, 0).trend()).isEqualTo(trend);
  }

  @Test
  void tenMinutesOfDelayedAndRepeatedPublications() {
    int[] published = {-45, 0, 60, 140, 140, 230, 305, 350, 440, 485};
    int missing = 0;
    int transitions = 0;
    String lastStatus = null;
    for (int second = 0; second < 600; second++) {
      var now = START.plusSeconds(second);
      if (second % 60 == 0) {
        delays.expire(now);
        var at = START.plusSeconds(published[second / 60]);
        delays.update(batch(now, trains(at, INNER, 180, 180, 180, 180, 180)));
      }
      var visible = delays.current(now);
      if (visible.isEmpty()) {
        missing++;
        continue;
      }
      var estimate = visible.getFirst();
      assertThat(estimate.validUntil()).isAfter(now);
      if (lastStatus != null && !lastStatus.equals(estimate.status())) transitions++;
      lastStatus = estimate.status();
    }
    assertThat(missing).isEqualTo(60);
    assertThat(transitions).isOne();
    assertThat(lastStatus).isEqualTo("delayed");
  }
}
