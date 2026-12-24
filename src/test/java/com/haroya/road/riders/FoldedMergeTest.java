package com.haroya.road.riders;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.riders.DatedMerge.Sighting;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class FoldedMergeTest {
  private static final LocalDate FIRST = LocalDate.of(2026, 9, 10);
  private static final String[] ONE = {"各停"}, TWO = {"各停", "急行"};

  private record Line(int[] offsets, String[] grades, double late, double told) {}

  private static final List<Line> EVEN =
      List.of(
          new Line(every(12), ONE, 0.5, 0),
          new Line(every(20), ONE, 1, 0.7),
          new Line(every(30), ONE, 2, 0.7));
  private static final List<Line> HARD =
      List.of(
          new Line(every(15), ONE, 1.5, 0),
          new Line(every(6), ONE, 3, 0),
          new Line(every(5), ONE, 1, 0),
          new Line(every(10), TWO, 0.5, 0.7),
          new Line(every(10), TWO, 2, 0.7),
          new Line(new int[] {0, 12, 20, 35, 47}, ONE, 0.5, 0),
          new Line(new int[] {0, 12, 20, 35, 47}, TWO, 0.5, 0.7),
          new Line(new int[] {0, 5, 20, 25, 40, 45}, ONE, 0.5, 0),
          new Line(new int[] {0, 5, 20, 25, 40, 45}, TWO, 0.5, 0.7),
          new Line(new int[] {0, 15, 30, 35, 50}, ONE, 0.5, 0));

  private static int[] every(int minutes) {
    var offsets = new int[60 / minutes];
    for (int i = 0; i < offsets.length; i++) offsets[i] = i * minutes;
    return offsets;
  }

  private static List<Sighting> ridden(Line line, int days, double share, long seed) {
    var random = new Random(seed);
    var seen = new ArrayList<Sighting>();
    for (int day = 0; day < days; day++) {
      double previous = -9;
      for (int hour = 9; hour < 18; hour++)
        for (int i = 0; i < line.offsets.length; i++) {
          double planned = hour * 60 + line.offsets[i];
          double left =
              Math.max(planned - line.late * Math.log(1 - random.nextDouble()), previous + 1.1);
          previous = left;
          for (int rider = 0; rider < 2; rider++) {
            if (random.nextDouble() >= share) continue;
            boolean told = random.nextDouble() < line.told;
            seen.add(
                new Sighting(
                    FIRST.toEpochDay() + day,
                    (int) left + (rider == 1 && random.nextDouble() < 0.2 ? 1 : 0),
                    told ? line.grades[i % line.grades.length] : "",
                    told && random.nextBoolean()));
          }
        }
    }
    return seen;
  }

  static Merge.Folded folded(List<Sighting> sightings) {
    return folded(sightings, LocalDate.MIN);
  }

  private static Merge.Folded folded(List<Sighting> sightings, LocalDate dropOnceBefore) {
    record Minute(LocalDate month, int minute, String grade) {}
    var days = new TreeMap<Long, List<Merge.Sighting>>();
    for (var s : sightings)
      days.computeIfAbsent(s.day(), k -> new ArrayList<>())
          .add(new Merge.Sighting(s.minute(), s.grade(), s.chosen()));
    var minutes = new HashMap<Minute, Integer>();
    var folded = new Merge.Folded();
    days.forEach(
        (day, seen) -> {
          var month = LocalDate.ofEpochDay(day).withDayOfMonth(1);
          var one = Merge.day(seen);
          for (var train : one.trains())
            minutes.merge(new Minute(month, train.minute(), train.grade()), 1, Integer::sum);
          one.tallies().forEach(folded::add);
        });
    var totals = new HashMap<Minute, Integer>();
    minutes.forEach(
        (key, count) -> totals.merge(new Minute(key.month, key.minute, ""), count, Integer::sum));
    var sums = new HashMap<Minute, Integer>();
    minutes.forEach(
        (key, count) -> {
          if (totals.get(new Minute(key.month, key.minute, "")) > 1
              || !key.month.isBefore(dropOnceBefore))
            sums.merge(new Minute(LocalDate.MIN, key.minute, key.grade), count, Integer::sum);
        });
    sums.forEach((key, count) -> folded.add(new Merge.Seen(key.minute, key.grade, count)));
    return folded;
  }

  private static final class Agreement {
    int bands, same, shown, hidden, departures, found, sameDays;

    void compare(DatedMerge.Table dated, Merge.Table folded) {
      assertThat(folded.days()).isEqualTo(dated.days());
      for (var before : dated.bands()) {
        bands++;
        var found = folded.bands().stream().filter(b -> b.band().equals(before.band())).findFirst();
        if (found.isEmpty()) {
          hidden++;
          continue;
        }
        var after = found.get();
        assertThat(after.state().equals("collecting"))
            .isEqualTo(before.state().equals("collecting"));
        if (!after.state().equals(before.state())) {
          if (after.state().equals("times")) shown++;
          else hidden++;
          continue;
        }
        same++;
        assertThat(after.perHour()).isEqualTo(before.perHour());
        for (var departure : dated.departures()) {
          if (!RideBand.of(departure.minute()).id.equals(before.band())) continue;
          departures++;
          for (var other : folded.departures())
            if (other.minute() == departure.minute()
                && Objects.equals(other.grade(), departure.grade())) {
              this.found++;
              if (other.days() == departure.days()) sameDays++;
              break;
            }
        }
      }
    }

    static double share(int part, int whole) {
      return (double) part / whole;
    }

    @Override
    public String toString() {
      return "bands=%d same=%d shown=%d hidden=%d departures=%d found=%d sameDays=%d"
          .formatted(bands, same, shown, hidden, departures, found, sameDays);
    }
  }

  private static Agreement agreement(List<Line> lines, LocalDate dropOnceBefore) {
    var agreement = new Agreement();
    for (var line : lines)
      for (int days : new int[] {14, 40, 90})
        for (double share : new double[] {0.1, 0.4})
          for (long seed = 0; seed < 40; seed++) {
            var seen = ridden(line, days, share, seed);
            agreement.compare(DatedMerge.table(seen), Merge.table(folded(seen, dropOnceBefore)));
          }
    return agreement;
  }

  @Test
  void evenLinesReachTheSameDecisionsAsBeforeFolding() {
    var agreement = agreement(EVEN, LocalDate.MIN);
    assertThat(Agreement.share(agreement.same, agreement.bands)).isGreaterThan(0.995);
    assertThat(Agreement.share(agreement.found, agreement.departures)).isGreaterThan(0.995);
    assertThat(Agreement.share(agreement.sameDays, agreement.departures)).isGreaterThan(0.99);
  }

  @Test
  void unevenLateAndFrequentLinesErrTowardsShowingNothing() {
    var agreement = agreement(HARD, LocalDate.MIN);
    assertThat(Agreement.share(agreement.same, agreement.bands)).isGreaterThan(0.9);
    assertThat(Agreement.share(agreement.shown, agreement.bands)).isLessThan(0.01);
    assertThat(Agreement.share(agreement.found, agreement.departures)).isGreaterThan(0.97);
  }

  @Test
  void droppingMinutesSeenOnceInOldMonthsCostsMostOnLinesWithoutARhythm() {
    var even = agreement(EVEN, LocalDate.of(2026, 11, 1));
    assertThat(Agreement.share(even.same, even.bands)).as("%s", even).isGreaterThan(0.98);
    assertThat(Agreement.share(even.shown, even.bands)).as("%s", even).isLessThan(0.005);
    var hard = agreement(HARD, LocalDate.of(2026, 11, 1));
    assertThat(Agreement.share(hard.same, hard.bands)).as("%s", hard).isGreaterThan(0.88);
    assertThat(Agreement.share(hard.shown, hard.bands)).as("%s", hard).isLessThan(0.05);
  }

  @Test
  void anUngradedTimeJoinsBeforeAnyGradeAtTheSameMinute() {
    var folded = new Merge.Folded();
    folded.add(new Merge.Tally(Merge.OBSERVED, "", 0), 20);
    folded.add(new Merge.Tally("gap", "day", 20), 10);
    folded.add(new Merge.Seen(600, "急行", 4));
    folded.add(new Merge.Seen(600, "各停", 5));
    for (int minute = 600; minute < 960; minute += 20) folded.add(new Merge.Seen(minute, "", 6));
    assertThat(Merge.table(folded).departures())
        .filteredOn(d -> d.minute() == 600)
        .containsExactlyInAnyOrder(
            new Merge.Departure(600, 11, "各停"), new Merge.Departure(600, 4, "急行"));
  }
}
