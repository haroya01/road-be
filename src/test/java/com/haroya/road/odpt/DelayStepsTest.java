package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.odpt.DelayStep.Key;
import com.haroya.road.odpt.TrainBoard.Train;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DelayStepsTest {
  static final Instant START = Instant.parse("2026-12-23T08:58:00Z");
  private static final String KEIO = "odpt.Railway:Keio.Keio";
  private static final String LOCAL = "odpt.TrainType:Keio.Local";
  private static final String EXPRESS = "odpt.TrainType:Keio.Express";
  private final DelaySteps steps = new DelaySteps();

  private static Train train(
      String number, String type, String station, Integer delay, Instant at) {
    return new Train(
        "line",
        number,
        station,
        null,
        null,
        null,
        "Keio",
        "odptTrain",
        "2026-12-23",
        at,
        "nearStation",
        delay,
        "run",
        at,
        at.plusSeconds(120),
        KEIO,
        "odpt.RailDirection:Outbound",
        List.of(),
        null,
        type,
        null);
  }

  private Map<Key, Integer> see(int minute, String type, String station, Integer delay) {
    var at = START.plusSeconds(60L * minute);
    return steps.update(
        List.of(train("1", type, station, delay, at), train("9", EXPRESS, "far", 0, at)), at);
  }

  private static Key step(int hour, String station, int before, int after) {
    return new Key(
        LocalDate.parse("2026-12-23"),
        (byte) hour,
        KEIO,
        "odpt.RailDirection:Outbound",
        LOCAL,
        station,
        (short) before,
        (short) after);
  }

  @Test
  void waitingAtAStationIsCountedOnceWhenTheTrainLeaves() {
    assertThat(see(0, LOCAL, "a", 60)).isEmpty();
    assertThat(see(1, LOCAL, "b", 60)).isEmpty();
    assertThat(see(2, LOCAL, "b", 240)).isEmpty();
    assertThat(see(3, LOCAL, "c", 239)).containsExactly(Map.entry(step(18, "b", 1, 4), 1));
    assertThat(see(3, LOCAL, "d", 0)).isEmpty();
    assertThat(see(4, LOCAL, "d", 180)).containsExactly(Map.entry(step(18, "c", 4, 3), 1));
  }

  @Test
  void aTrainLostForTenMinutesStartsAgain() {
    see(0, LOCAL, "a", 0);
    see(1, LOCAL, "b", 0);
    assertThat(see(12, LOCAL, "c", 600)).isEmpty();
    assertThat(see(13, LOCAL, "d", 600)).isEmpty();
    assertThat(see(14, LOCAL, "e", 600)).containsExactly(Map.entry(step(18, "d", 10, 10), 1));
  }

  @Test
  void aTrainWithoutADelayOrATypeIsNotCounted() {
    see(0, LOCAL, "a", null);
    see(1, LOCAL, "b", null);
    assertThat(see(2, LOCAL, "c", null)).isEmpty();
    see(3, null, "a", 0);
    see(4, null, "b", 0);
    assertThat(see(5, null, "c", 0)).isEmpty();
  }

  @Test
  void aLineWithOneKindOfTrainIsNotCounted() {
    for (int minute = 0; minute < 5; minute++)
      assertThat(see(minute, EXPRESS, "s" + minute, 60)).isEmpty();
  }
}
