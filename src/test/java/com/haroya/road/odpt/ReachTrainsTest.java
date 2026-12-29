package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.odpt.StationData.Destination;
import com.haroya.road.odpt.TrainLinks.Call;
import com.haroya.road.odpt.TrainLinks.Leg;
import com.haroya.road.odpt.TrainLinks.Train;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReachTrainsTest {
  private static final String ODAWARA = "655f3e84e3";
  private static final String TAMA = "bb8f2f1e4c";
  private static final List<String> MAIN = TrainRoute.path(ODAWARA);
  private static final List<String> BRANCH = TrainRoute.path(TAMA);
  private static final String BORDER = "s004227";

  private static Train train(
      List<String> stops,
      int from,
      int step,
      int depart,
      String end,
      String number,
      boolean origin) {
    var destination = new Destination("odpt.Station:Test." + end, end);
    var call = new Call(depart, null, destination, number, origin);
    int start = depart * 60;
    return new Train(
        1,
        null,
        end,
        List.of(
            new Leg(
                stops.get(from), stops.get(from + step), start, start + 120, start + 120, null)),
        call,
        call);
  }

  private static Train up(int depart, String end, String number) {
    int at = MAIN.indexOf(BORDER);
    return train(MAIN, at - 1, 1, depart, end, number, false);
  }

  private static Train down(int depart, String end, String number, boolean origin) {
    int at = BRANCH.indexOf(BORDER);
    return train(BRANCH, at, at == 0 ? 1 : -1, depart, end, number, origin);
  }

  private static int joined(String other, Train before, Train after) {
    var trains = new ReachTrains();
    trains.add("Odakyu", ODAWARA, List.of(before));
    trains.add(other, TAMA, List.of(after));
    var graph = new ReachGraph.Builder();
    int joined = trains.into(graph);
    assertThat(graph.build().size()).isEqualTo(2);
    return joined;
  }

  @Test
  void equalSectionsStillConnectIndividually() {
    var trains = new ReachTrains();
    trains.add("Odakyu", ODAWARA, List.of(up(600, "end", null), up(600, "end", null)));
    trains.add(
        "Odakyu", TAMA, List.of(down(603, "end", null, false), down(603, "end", null, false)));
    assertThat(trains.into(new ReachGraph.Builder())).isEqualTo(2);
  }

  @Test
  void aTrainGoesOnWhenTheNextOneHasTheSameDestinationSoonAfter() {
    assertThat(joined("Odakyu", up(600, "end", null), down(603, "end", null, false))).isOne();
    assertThat(joined("Odakyu", up(600, "end", null), down(603, "else", null, false))).isZero();
    assertThat(joined("Odakyu", up(600, "end", null), down(615, "end", null, false))).isZero();
    assertThat(joined("Odakyu", up(600, "end", null), down(603, "end", null, true))).isZero();
    assertThat(joined("Odakyu", up(600, BORDER, null), down(603, BORDER, null, false))).isZero();
  }

  @Test
  void numbersMayChangeWhereOriginsAreMarked() {
    var trains = new ReachTrains();
    trains.add("Odakyu", ODAWARA, List.of(up(600, "end", "1")));
    trains.add("Odakyu", TAMA, List.of(down(603, "end", "2", false), down(700, "end", "3", true)));
    assertThat(trains.into(new ReachGraph.Builder())).isOne();
  }

  @Test
  void aTrainListedOnTheNextLineBeforeTheBorderIsCarriedToIt() {
    assertThat(cutShort(2, 610, "end", "1", "1")).isOne();
    assertThat(cutShort(2, 610, "else", "1", "1")).isZero();
    assertThat(cutShort(2, 690, "end", "1", "1")).isZero();
    assertThat(cutShort(2, 610, "end", "1", "2")).isZero();
  }

  @Test
  void aMissingNumberCanOnlyBridgeOneStopToTheSameDestination() {
    assertThat(cutShort(1, 605, "end", null, null)).isOne();
    assertThat(cutShort(2, 605, "end", null, null)).isZero();
    assertThat(cutShort(1, 605, "else", null, null)).isZero();
    assertThat(cutShort(1, 605, "end", "1", "2")).isZero();
  }

  private static int cutShort(int gap, int depart, String end, String number, String next) {
    int at = MAIN.indexOf(BORDER);
    var destination = new Destination("odpt.Station:Test.end", "end");
    var first = new Call(600, null, destination, number, false);
    var last = new Call(602, null, destination, number, false);
    var before =
        new Train(
            1,
            null,
            "end",
            List.of(
                new Leg(MAIN.get(at - gap - 1), MAIN.get(at - gap), 36_000, 36_090, 36_120, null)),
            first,
            last);
    var trains = new ReachTrains();
    trains.add("Odakyu", ODAWARA, List.of(before));
    trains.add("Odakyu", TAMA, List.of(down(depart, end, next, false)));
    var graph = new ReachGraph.Builder();
    int joined = trains.into(graph);
    assertThat(graph.build().size()).isEqualTo(2 + joined);
    return joined;
  }

  @Test
  void numbersDecideWithinOneOperator() {
    assertThat(joined("Odakyu", up(600, "end", "1"), down(603, "else", "1", false))).isOne();
    assertThat(joined("Odakyu", up(600, "end", "1"), down(603, "end", "2", false))).isZero();
    assertThat(joined("Tokyu", up(600, "end", "1"), down(603, "end", "2", false))).isOne();
  }
}
