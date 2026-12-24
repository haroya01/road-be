package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.odpt.StationData.Destination;
import com.haroya.road.odpt.TrainLinks.Call;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BoardingsTest {
  private static final String LINE = "655f3e84e3";
  private static final List<String> PATH = TrainRoute.path(LINE);
  private final Map<String, List<Call>> board = new HashMap<>();

  private void run(String type, int start, int each, List<Integer> stops, int waitAt, int wait) {
    var end = new Destination("odpt.Station:Test.end", PATH.get(20));
    int minute = start;
    int before = 0;
    for (int at : stops) {
      minute += each * (at - before) / 10;
      if (at == waitAt) minute += wait;
      board
          .computeIfAbsent(PATH.get(at), k -> new ArrayList<>())
          .add(new Call(minute, type, end, null, at == 0));
      before = at;
    }
  }

  private static List<Integer> every(int step) {
    var stops = new ArrayList<Integer>();
    for (int i = 0; i < 20; i += step) stops.add(i);
    return stops;
  }

  private List<Boardings.Boarding> next(int from, int to) {
    var trains = TrainLinks.all(0, LINE, Map.of("out", board));
    return new Boardings(TrainRoute.paths(LINE), trains)
        .next(PATH.get(from), PATH.get(to), 600 * 60, 640 * 60);
  }

  @Test
  void aLocalHeldWhileAnExpressRunsPastIsToldWhereItWaits() {
    run("Local", 500, 20, every(1), -1, 0);
    run("Local", 600, 20, every(1), 10, 4);
    run("Express", 610, 10, every(5), -1, 0);
    var trains = next(0, 15);
    assertThat(trains)
        .extracting(Boardings.Boarding::trainType)
        .containsExactly("Local", "Express");
    assertThat(trains.getFirst().waits())
        .singleElement()
        .satisfies(
            wait -> {
              assertThat(wait.station()).isEqualTo(PATH.get(10));
              assertThat(wait.trainType()).isEqualTo("Express");
              assertThat(wait.seconds()).isEqualTo(270);
            });
    assertThat(trains.getLast().waits()).isEmpty();
    assertThat(trains.getFirst().arrive()).isGreaterThan(trains.getLast().arrive());
  }

  @Test
  void aWaitAtOrBeyondTheStationToGetOffAtIsNotTold() {
    run("Local", 500, 20, every(1), -1, 0);
    run("Local", 600, 20, every(1), 10, 4);
    run("Express", 610, 10, every(5), -1, 0);
    assertThat(next(0, 10).getFirst().waits()).isEmpty();
    assertThat(next(0, 9).getFirst().waits()).isEmpty();
  }

  @Test
  void aLongStopWithNothingGoingPastAndAPassOnTheMoveAreNotWaits() {
    run("Local", 500, 20, every(1), -1, 0);
    run("Local", 600, 20, every(1), 10, 4);
    assertThat(next(0, 15)).singleElement().satisfies(t -> assertThat(t.waits()).isEmpty());
    board.clear();
    run("Local", 500, 20, every(1), -1, 0);
    run("Local", 600, 20, every(1), -1, 0);
    run("Express", 606, 10, every(5), -1, 0);
    assertThat(next(0, 15)).hasSize(2).allSatisfy(t -> assertThat(t.waits()).isEmpty());
  }

  @Test
  void aTrainThatSeemsToStandForLongIsLeftOut() {
    run("Local", 500, 20, every(1), -1, 0);
    run("Local", 600, 20, every(1), 10, 16);
    assertThat(next(0, 9)).hasSize(1);
    assertThat(next(0, 15)).isEmpty();
  }

  @Test
  void aTrainThatRunsPastTheStationToGetOffAtIsNoChoice() {
    run("Local", 600, 20, every(1), -1, 0);
    run("Express", 610, 10, every(5), -1, 0);
    assertThat(next(0, 7)).extracting(Boardings.Boarding::trainType).containsExactly("Local");
    assertThat(next(7, 0)).isEmpty();
  }
}
