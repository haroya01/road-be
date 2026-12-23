package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.odpt.ReachScan.Closure;
import com.haroya.road.odpt.ReachScan.Light;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReachScanTest {
  private static final int EIGHT = 8 * 3600;
  private final ReachGraph.Builder graph = new ReachGraph.Builder();

  private static int at(int hour, int minute) {
    return hour * 3600 + minute * 60;
  }

  private void ride(int train, String line, String a, int depart, String b, int arrive) {
    String hop = line + "|" + (a.compareTo(b) < 0 ? a + "|" + b : b + "|" + a);
    int path = graph.path(graph.node(a, line, ""), graph.node(b, line, ""), List.of(hop));
    graph.leg(train, depart, arrive, path, true, true);
  }

  private void ride(String line, String a, int depart, String b, int arrive) {
    ride(graph.train(null), line, a, depart, b, arrive);
  }

  private ReachScan.Result from(String origin, String home, int time, int dwell, int access) {
    return ReachScan.of(graph.build(), origin, home, time, dwell, access);
  }

  @Test
  void sameLineNeedsFiveMinutesAndAnotherLineTen() {
    ride("red", "a", at(8, 0), "b", at(8, 10));
    ride("red", "b", at(8, 14), "c", at(8, 20));
    ride("red", "b", at(8, 15), "c", at(8, 25));
    ride("blue", "b", at(8, 19), "d", at(8, 30));
    ride("blue", "b", at(8, 20), "d", at(8, 40));
    var stations = from("a", "a", EIGHT - 60, 0, 0).stations();
    assertThat(stations.get("c").arrival()).isEqualTo(at(8, 25));
    assertThat(stations.get("d").arrival()).isEqualTo(at(8, 40));
    assertThat(stations.get("d").changes()).isEqualTo(1);
  }

  @Test
  void stayingOnTheSameTrainAcrossLinesIsNotAChange() {
    int train = graph.train(null);
    ride(train, "red", "a", at(8, 0), "b", at(8, 10));
    ride(train, "blue", "b", at(8, 11), "c", at(8, 20));
    var place = from("a", "a", EIGHT - 60, 0, 0).stations().get("c");
    assertThat(place.arrival()).isEqualTo(at(8, 20));
    assertThat(place.changes()).isZero();
  }

  @Test
  void lightTellsWhetherTheWayBackIsStillThere() {
    ride("red", "a", at(20, 0), "b", at(20, 30));
    ride("red", "a", at(21, 0), "b", at(21, 30));
    ride("red", "b", at(21, 0), "a", at(21, 30));
    var place = from("a", "a", at(19, 0), 0, 0).stations().get("b");
    assertThat(place.light()).isEqualTo(Light.DAY);
    assertThat(place.last()).isEqualTo(at(21, 0));
    assertThat(place.spare()).isEqualTo(25 * 60);
    assertThat(place.outbound()).isEqualTo(at(21, 0));
    assertThat(place.roundTrip()).isEqualTo(at(20, 0));
    assertThat(from("a", "a", at(20, 30), 0, 0).stations().get("b").light()).isEqualTo(Light.DUSK);
    assertThat(from("a", "a", at(19, 0), 1800, 0).stations().get("b").light())
        .isEqualTo(Light.DUSK);
    var late = from("a", "a", at(21, 0), 0, 0).stations().get("b");
    assertThat(late.light()).isEqualTo(Light.NIGHT);
    assertThat(late.closure()).isEqualTo(new Closure("departed"));
  }

  @Test
  void tellsWhichArrivalStillMakesTheLastTrainBack() {
    ride("red", "a", at(8, 0), "c", at(8, 20));
    ride("blue", "a", at(8, 0), "c", at(8, 22));
    ride("blue", "c", at(8, 29), "a", at(8, 50));
    var place = from("a", "a", EIGHT - 60, 0, 0).stations().get("c");
    assertThat(place.arrival()).isEqualTo(at(8, 20));
    assertThat(place.last()).isEqualTo(at(8, 29));
    assertThat(place.paired()).isEqualTo(at(8, 22));
    assertThat(from("a", "a", EIGHT - 60, 0, 0).stations().get("a").paired()).isNull();
  }

  @Test
  void theAnswerHoldsUntilTheNextTrainThatCanStillBeCaught() {
    ride("red", "a", at(8, 0), "b", at(8, 10));
    ride("red", "a", at(8, 30), "b", at(8, 40));
    assertThat(from("a", "a", EIGHT - 60, 0, 0).next()).isEqualTo(EIGHT);
    assertThat(from("a", "a", EIGHT - 60, 0, 300).next()).isEqualTo(at(8, 25));
    assertThat(from("a", "a", at(8, 30), 0, 0).next()).isEqualTo(ReachGraph.LIMIT);
  }

  @Test
  void aStationOutOfReachSaysWhy() {
    ride("red", "a", at(22, 0), "b", at(22, 10));
    ride("red", "a", at(22, 30), "b", at(22, 40));
    ride("blue", "b", at(22, 45), "c", at(22, 55));
    ride("blue", "d", at(5, 0), "b", at(5, 10));
    int express = graph.train("odpt.TrainType:X.Express");
    int past =
        graph.path(
            graph.node("a", "red", ""), graph.node("b", "red", ""), List.of("red|a|p", "red|b|p"));
    ride(graph.train("odpt.TrainType:X.Local"), "red", "a", at(21, 0), "p", at(21, 5));
    graph.leg(express, at(22, 32), at(22, 39), past, true, true);
    var places = from("a", "a", at(22, 10), 0, 0).stations();
    assertThat(places.get("c").closure()).isEqualTo(new Closure("missedTransfer"));
    assertThat(places.get("d").closure()).isEqualTo(new Closure("noConnection"));
    assertThat(places.get("p").closure())
        .isEqualTo(new Closure("passed", "odpt.TrainType:X.Express", true));
    assertThat(from("a", "a", at(22, 25), 0, 600).stations().get("b").closure())
        .isEqualTo(new Closure("missedAccess"));
  }

  @Test
  void aStationWithoutATimetableIsAnEmptyAnswer() {
    ride("red", "a", at(8, 0), "b", at(8, 10));
    ride("green", "x", at(8, 0), "y", at(8, 10));
    var unknown = from("nowhere", "a", EIGHT - 60, 0, 0);
    assertThat(unknown.stations()).isEmpty();
    assertThat(unknown.lines()).isEmpty();
    var apart = from("a", "x", EIGHT - 60, 0, 0);
    assertThat(apart.stations()).isEmpty();
    assertThat(apart.lines()).containsExactly("red");
    assertThat(from("a", "a", EIGHT - 60, 0, 0).stations()).containsOnlyKeys("a", "b");
  }

  @Test
  void tracksCarryTheLatestDepartures() {
    ride("red", "a", at(20, 0), "b", at(20, 30));
    ride("red", "a", at(21, 0), "b", at(21, 30));
    ride("red", "b", at(21, 0), "a", at(21, 30));
    var track = from("a", "a", at(19, 0), 0, 0).tracks().get("red|a|b");
    assertThat(track.light()).isEqualTo(Light.DAY);
    assertThat(track.arrival()).isEqualTo(at(20, 30));
    assertThat(track.outbound()).isEqualTo(at(21, 0));
    assertThat(track.roundTrip()).isEqualTo(at(20, 0));
  }

  @Test
  void theUsualWayIsTheFewestChangesThatWorkMostOfTheDay() {
    ride("red", "a", at(6, 0), "c", at(6, 50));
    for (int hour = 7; hour < 23; hour++) {
      ride("red", "a", at(hour, 0), "b", at(hour, 20));
      ride("red", "b", at(hour, 30), "c", at(hour, 50));
    }
    ride("red", "a", at(23, 0), "d", at(23, 5));
    ride("red", "d", at(23, 15), "b", at(23, 30));
    ride("red", "b", at(23, 40), "c", at(23, 59));
    var places = from("a", "a", at(5, 0), 0, 0).stations();
    assertThat(places.get("c").usualChanges()).isEqualTo(1);
    assertThat(places.get("c").usualLast()).isEqualTo(at(22, 0));
    assertThat(places.get("c").outbound()).isEqualTo(at(23, 0));
    assertThat(places.get("b").usualChanges()).isZero();
    assertThat(places.get("a").usualLast()).isNull();
  }

  @Test
  void theLastDirectTrainEndsBeforeTheLastWayWithAChange() {
    for (int hour = 6; hour < 23; hour++) ride("odakyu", "a", at(hour, 0), "c", at(hour, 40));
    ride("odakyu", "a", at(23, 0), "b", at(23, 20));
    ride("odakyu", "b", at(23, 30), "c", at(23, 55));
    var place = from("a", "a", at(22, 30), 0, 0).stations().get("c");
    assertThat(place.arrival()).isEqualTo(at(23, 55));
    assertThat(place.changes()).isEqualTo(1);
    assertThat(place.usualChanges()).isZero();
    assertThat(place.usualLast()).isEqualTo(at(22, 0));
    var tracks = from("a", "a", at(22, 30), 0, 0).tracks();
    assertThat(tracks.get("odakyu|a|c").usualLast()).isEqualTo(at(22, 0));
    assertThat(tracks.get("odakyu|b|c").outbound()).isEqualTo(at(23, 0));
    assertThat(tracks.get("odakyu|b|c").usualLast()).isEqualTo(at(22, 0));
  }
}
