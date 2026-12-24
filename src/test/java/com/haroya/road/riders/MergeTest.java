package com.haroya.road.riders;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.riders.DatedMerge.Sighting;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MergeTest {
  private static final int START = 10 * 60, END = 16 * 60;

  static List<Sighting> ridden(int every, double late, int days, double share, long seed) {
    var random = new Random(seed);
    var seen = new ArrayList<Sighting>();
    for (int day = 0; day < days; day++) {
      double previous = -9;
      for (int planned = START; planned < END - 20; planned += every) {
        double left = Math.max(planned - late * Math.log(1 - random.nextDouble()), previous + 1.1);
        previous = left;
        if (random.nextDouble() < share) seen.add(new Sighting(day, (int) left, "", false));
      }
    }
    return seen;
  }

  private static Merge.Table table(List<Sighting> seen) {
    return Merge.table(FoldedMergeTest.folded(seen));
  }

  private static String state(Merge.Table table) {
    return table.bands().stream()
        .filter(b -> b.band().equals("day"))
        .map(Merge.Band::state)
        .findFirst()
        .orElseThrow();
  }

  @ParameterizedTest
  @CsvSource({"12,0.5", "14,1.5", "20,1", "30,2"})
  void steadyLinesBecomeATimetableWithoutExtraTrains(int every, double late) {
    int times = 0;
    for (long seed = 0; seed < 40; seed++) {
      var table = table(ridden(every, late, 20, 0.35, seed));
      if (!state(table).equals("times")) continue;
      times++;
      int planned = (END - 20 - START + every - 1) / every;
      assertThat(table.departures().size()).isBetween(planned * 8 / 10, planned + 2);
      double off =
          table.departures().stream()
              .mapToInt(
                  d -> Math.min((d.minute() - START) % every, every - (d.minute() - START) % every))
              .average()
              .orElseThrow();
      assertThat(off).isLessThan(1);
    }
    assertThat(times).isGreaterThanOrEqualTo(36);
  }

  @ParameterizedTest
  @CsvSource({"6,3", "4,4", "5,3"})
  void lateStreetcarsNeverBecomeFalseTimetables(int every, double late) {
    int wrong = 0;
    for (long seed = 0; seed < 40; seed++) {
      var table = table(ridden(every, late, 20, 0.35, seed));
      if (state(table).equals("times")) wrong++;
      else assertThat(table.bands().getFirst().perHour()).isBetween(1, 60 / every + 3);
    }
    assertThat(wrong).isLessThanOrEqualTo(1);
  }

  @Test
  void waitsForTenDifferentDays() {
    assertThat(state(table(ridden(12, 0, 9, 1, 1)))).isEqualTo("collecting");
    assertThat(state(table(ridden(12, 0, 10, 1, 1)))).isEqualTo("times");
  }

  @Test
  void sameTrainOnOneDayCountsOnceAndTwoTrainsOnOneDayStayApart() {
    var seen = new ArrayList<Sighting>();
    for (int day = 0; day < 12; day++) {
      seen.add(new Sighting(day, 600, "", false));
      seen.add(new Sighting(day, 601, "急行", true));
      for (int minute = 605; minute < 700; minute += 10)
        seen.add(new Sighting(day, minute, "", false));
    }
    var departures = table(seen).departures();
    assertThat(departures.getFirst()).isEqualTo(new Merge.Departure(600, 12, "急行"));
    assertThat(departures.get(1).minute()).isEqualTo(605);
    assertThat(departures).hasSize(11);
  }

  @Test
  void differentGradesNeverMerge() {
    var seen = new ArrayList<Sighting>();
    for (int day = 0; day < 12; day++)
      for (int hour = 10; hour < 15; hour++) {
        seen.add(new Sighting(day, hour * 60, "各停", false));
        seen.add(new Sighting(day, hour * 60 + 20, day % 2 == 0 ? "急行" : "快速", true));
      }
    assertThat(table(seen).departures())
        .filteredOn(d -> d.minute() % 60 == 20)
        .extracting(Merge.Departure::grade)
        .containsOnly("急行", "快速")
        .hasSize(10);
  }

  @Test
  void nothingSeenIsAnEmptyTable() {
    assertThat(table(List.of())).isEqualTo(new Merge.Table(0, List.of(), List.of()));
  }
}
