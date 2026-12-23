package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.haroya.road.odpt.StationData.Destination;
import com.haroya.road.odpt.TrainLinks.Call;
import com.haroya.road.odpt.TrainLinks.Leg;
import com.haroya.road.odpt.TrainLinks.Train;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

class TrainLinksTest {
  private static final String ENOSHIMA = "35d588dd5d";
  private static final List<String> PATH = path();
  private static final String FIRST = PATH.getFirst();
  private static final String LAST = PATH.getLast();

  private final Map<String, Map<String, List<Call>>> board = new HashMap<>();

  private static List<String> path() {
    var path = TrainRoute.path(ENOSHIMA);
    return path.getFirst().equals("s004426") ? path : path.reversed();
  }

  private static Destination at(String station) {
    return new Destination("odpt.Station:Odakyu.Enoshima." + station, station);
  }

  private void train(
      String direction, String type, Destination to, String number, int[] stops, int... minutes) {
    for (int i = 0; i < stops.length; i++) {
      board
          .computeIfAbsent(direction, k -> new HashMap<>())
          .computeIfAbsent(PATH.get(stops[i]), k -> new ArrayList<>())
          .add(new Call(minutes[i], type, to, number, false));
    }
  }

  private void local(int start, int minute, Destination to) {
    for (int i = start; i < PATH.size() - 1; i++)
      train("Out", "Local", to, null, new int[] {i}, minute + 2 * (i - start));
  }

  private void back(int minute) {
    for (int i = 1; i < PATH.size(); i++)
      train("In", "Local", at(FIRST), null, new int[] {i}, minute + 2 * (PATH.size() - 1 - i));
  }

  private List<Train> trains() {
    return new TrainLinks(7, ENOSHIMA, TrainRoute.path(ENOSHIMA)).trains(board);
  }

  private List<Train> outbound() {
    return trains().stream().filter(t -> !FIRST.equals(t.destination())).toList();
  }

  private static List<Integer> departures(Train train) {
    return train.legs().stream().map(leg -> leg.depart() / 60).toList();
  }

  @Test
  void separateDeparturesBecomeOneTrainUpToTheTerminal() {
    local(0, 600, at(LAST));
    back(600);
    var train = outbound();
    assertThat(train).hasSize(1);
    var legs = train.getFirst().legs();
    assertThat(legs).hasSize(PATH.size() - 1);
    assertThat(legs.getFirst())
        .isEqualTo(new Leg(FIRST, PATH.get(1), 36000, 36090, 36120, "Local"));
    assertThat(legs.getLast().to()).isEqualTo(LAST);
    assertThat(legs.getLast().arrive()).isEqualTo(legs.getLast().leave());
    for (int i = 1; i < legs.size(); i++) {
      assertThat(legs.get(i).from()).isEqualTo(legs.get(i - 1).to());
      assertThat(legs.get(i).depart()).isEqualTo(legs.get(i - 1).leave());
    }
  }

  @Test
  void waitingTrainArrivesAfterTheShortestRideAndLeavesLater() {
    train("Out", "Local", at(LAST), null, new int[] {0, 1}, 600, 602);
    train("Out", "Local", at(LAST), null, new int[] {0, 1}, 620, 628);
    back(600);
    assertThat(outbound())
        .extracting(t -> t.legs().getFirst())
        .extracting(Leg::depart, Leg::arrive, Leg::leave)
        .containsExactly(tuple(36000, 36090, 36120), tuple(37200, 37290, 37680));
  }

  @Test
  void expressOvertakesALocalWithoutSwappingTrains() {
    train("Out", "Local", at(LAST), null, new int[] {0, 1, 2, 3, 4}, 600, 603, 606, 615, 618);
    train("Out", "Express", at(LAST), null, new int[] {0, 3, 4}, 605, 610, 612);
    back(600);
    assertThat(outbound())
        .extracting(Train::trainType, TrainLinksTest::departures)
        .containsExactly(
            tuple("Local", List.of(600, 603, 606, 615)), tuple("Express", List.of(605, 610)));
    assertThat(outbound().getLast().legs().getFirst().to()).isEqualTo(PATH.get(3));
  }

  @Test
  void trainsStartAndEndInTheMiddle() {
    local(0, 600, at(LAST));
    local(5, 604, at(LAST));
    train("Out", "Local", at(PATH.get(3)), null, new int[] {0, 1, 2}, 603, 605, 607);
    back(600);
    assertThat(outbound())
        .extracting(t -> t.legs().getFirst().from(), t -> t.legs().getLast().to())
        .containsExactlyInAnyOrder(
            tuple(FIRST, LAST), tuple(PATH.get(5), LAST), tuple(FIRST, PATH.get(3)));
  }

  @Test
  void markedOriginNeverContinuesAnotherTrain() {
    train("Out", "Local", at(LAST), null, new int[] {0, 1, 2}, 600, 604, 606);
    board.get("Out").get(PATH.get(1)).add(new Call(602, "Local", at(LAST), null, true));
    train("Out", "Local", at(LAST), null, new int[] {2}, 603);
    back(600);
    assertThat(outbound())
        .extracting(TrainLinksTest::departures)
        .containsExactlyInAnyOrder(List.of(600, 604), List.of(602));
  }

  @Test
  void numbersDecideWhereTimesAreAmbiguous() {
    train("Out", "Local", at(LAST), "A", new int[] {0, 1, 2}, 600, 610, 612);
    train("Out", "Local", at(LAST), "B", new int[] {0, 1, 2}, 603, 605, 607);
    back(600);
    assertThat(outbound())
        .extracting(TrainLinksTest::departures)
        .containsExactly(List.of(600, 610), List.of(603, 605));
  }

  @Test
  void changingTypeOnTheWayIsStillTheSameTrain() {
    train("Out", "Express", at(LAST), null, new int[] {0, 3}, 600, 606);
    train("Out", "Local", at(LAST), null, new int[] {5, 6}, 611, 613);
    back(600);
    var train = outbound();
    assertThat(train).hasSize(1);
    assertThat(train.getFirst().legs())
        .extracting(Leg::trainType)
        .containsExactly("Express", "Express", "Local");
    assertThat(departures(train.getFirst())).containsExactly(600, 606, 611);
  }

  @Test
  void midnightIsJustAnotherMinute() {
    local(0, 1430, at(LAST));
    back(1430);
    assertThat(outbound()).hasSize(1);
    assertThat(outbound().getFirst().legs().getLast().depart()).isGreaterThan(86400);
  }

  @Test
  void throughTrainRunsToTheStationWhereItLeavesTheLine() {
    local(0, 600, at(LAST));
    back(600);
    train(
        "In",
        "Express",
        new Destination("odpt.Station:Odakyu.Odawara.Shinjuku", "s003700"),
        null,
        new int[] {3, 2, 1},
        700,
        702,
        704);
    assertThat(trains())
        .filteredOn(t -> "s003700".equals(t.destination()))
        .singleElement()
        .satisfies(t -> assertThat(t.legs().getLast().to()).isEqualTo(FIRST));
  }

  @Test
  void throughTrainLeavesAtTheBranchEvenIfItsDestinationIsAlsoOnTheLine() {
    var path = TrainRoute.path("25b1faa626");
    var order = path.getFirst().equals("s003390") ? path : path.reversed();
    int nerima = order.indexOf("s003328");
    var calls = new HashMap<String, List<Call>>();
    var home = new Destination("odpt.Station:Seibu.Ikebukuro.Ikebukuro", order.getFirst());
    var subway = new Destination("odpt.Station:TokyoMetro.Yurakucho.Ikebukuro", order.getFirst());
    for (int i = nerima + 2; i > 0; i--)
      calls.put(
          order.get(i),
          new ArrayList<>(List.of(new Call(600 - 2 * i, "Local", home, null, false))));
    calls.get(order.get(nerima + 2)).add(new Call(700, "Local", subway, null, false));
    calls.get(order.get(nerima + 1)).add(new Call(702, "Local", subway, null, false));
    var trains = new TrainLinks(7, "25b1faa626", path).trains(Map.of("In", calls));
    assertThat(trains)
        .extracting(t -> t.legs().getFirst().depart() / 60, t -> t.legs().getLast().to())
        .contains(tuple(700, order.get(nerima)));
  }

  @Test
  void unknownWayOrUnknownRideIsLeftOut() {
    var away = new Destination("odpt.Station:Other.Line.Far", null);
    train("Out", "Local", away, null, new int[] {0, 1}, 600, 602);
    train("In", "Local", away, null, new int[] {1, 0}, 600, 602);
    assertThat(trains()).isEmpty();
    board.clear();
    train("Out", "Local", at(LAST), null, new int[] {4}, 600);
    assertThat(trains()).isEmpty();
  }

  @Test
  void idsSurviveOtherOrdersAndDifferBetweenLinesAndTrains() {
    for (int i = 0; i < 20; i++) {
      local(0, 600 + 10 * i, at(LAST));
      back(600 + 10 * i);
    }
    train("Out", "Express", at(LAST), null, new int[] {0, 3}, 600, 606);
    train("Out", "Express", at(PATH.get(5)), null, new int[] {0, 3}, 600, 606);
    var before = trains();
    board.values().forEach(stations -> stations.replaceAll((k, v) -> v.reversed()));
    assertThat(trains()).containsExactlyInAnyOrderElementsOf(before);
    var other = new TrainLinks(8, ENOSHIMA, TrainRoute.path(ENOSHIMA)).trains(board);
    var ids = new ArrayList<Long>();
    before.forEach(t -> ids.add(t.id()));
    other.forEach(t -> ids.add(t.id()));
    assertThat(ids)
        .hasSize(84)
        .doesNotHaveDuplicates()
        .allMatch(id -> id >= 1_000_000_000L && id <= Integer.MAX_VALUE);
  }

  @Test
  void aLineOfTwoStationsTakesItsRideFromTheDistance() {
    var path = TrainRoute.path("d3257b2c74");
    var end = new Destination("odpt.Station:Tobu.Daishi.Daishimae", path.getLast());
    var calls = Map.of(path.getFirst(), List.of(new Call(600, "Local", end, "1", false)));
    assertThat(new TrainLinks(7, "d3257b2c74", path).trains(Map.of("Outbound", copy(calls))))
        .singleElement()
        .satisfies(
            train ->
                assertThat(train.legs())
                    .singleElement()
                    .satisfies(
                        leg -> {
                          assertThat(leg.to()).isEqualTo(path.getLast());
                          assertThat(leg.arrive() - leg.depart()).isBetween(120, 240);
                        }));
  }

  @Test
  void aTrainFromTheBranchContinuesOnTheTrunk() {
    String line = "6fef0d0c82";
    var trunk = TrainRoute.path(line).reversed();
    int fork = trunk.indexOf("s003479");
    String before = trunk.get(fork - 1);
    String next = trunk.get(fork + 1);
    var north = new Destination("odpt.Station:Tobu.TobuSkytree.Far", trunk.getLast());
    var asakusa = new Destination("odpt.Station:Tobu.TobuSkytree.Asakusa", trunk.getFirst());
    var subway = new Destination("odpt.Station:TokyoMetro.Hanzomon.Shibuya", null);
    var out =
        Map.of(
            "s003526",
            List.of(new Call(600, "Express", north, "B1", false)),
            before,
            List.of(new Call(596, "Local", north, "A1", false)),
            "s003479",
            List.of(
                new Call(599, "Local", north, "A1", false),
                new Call(603, "Express", north, "B1", false)),
            next,
            List.of(
                new Call(602, "Local", north, "A1", false),
                new Call(606, "Express", north, "B1", false)));
    var in =
        Map.of(
            next,
            List.of(
                new Call(700, "Local", asakusa, "A2", false),
                new Call(710, "Express", subway, "B2", false)),
            "s003479",
            List.of(
                new Call(703, "Local", asakusa, "A2", false),
                new Call(713, "Express", subway, "B2", false)),
            before,
            List.of(new Call(706, "Local", asakusa, "A2", false)));
    var trains = TrainLinks.all(7, line, Map.of("Outbound", copy(out), "Inbound", copy(in)));
    assertThat(trains)
        .extracting(
            train -> train.first().number(),
            train -> train.legs().getFirst().from(),
            train -> train.legs().getLast().to())
        .containsExactlyInAnyOrder(
            tuple("A1", before, next),
            tuple("B1", "s003526", next),
            tuple("A2", next, before),
            tuple("B2", next, "s003526"));
    assertThat(trains).extracting(TrainLinks.Train::id).doesNotHaveDuplicates();
  }

  @Test
  void everyPathFollowsTheTracksAndLeavesTheTrunkOnce() {
    for (String line : List.of("6fef0d0c82", "27cd783492", "b8fbae068d")) {
      var paths = TrainRoute.paths(line);
      assertThat(paths).hasSize(2);
      for (var path : paths)
        for (int i = 1; i < path.size(); i++)
          assertThat(TrainRoute.adjacent(line, path.get(i - 1), path.get(i))).isTrue();
      assertThat(paths.getLast()).filteredOn(paths.getFirst()::contains).hasSize(1);
    }
  }

  @Test
  void railwaysOfOneLineWithOppositeDirectionNamesAreOneTrain() {
    String line = "a82a9e1f92";
    var path = TrainRoute.path(line);
    int tokyo = path.indexOf("s003766");
    int step = path.indexOf("s004173") > tokyo ? 1 : -1;
    String before = path.get(tokyo - step);
    String next = path.get(tokyo + step);
    var chiba = new Destination("odpt.Station:JR-East.Sobu.Chiba", "s004173");
    var south = new Destination("odpt.Station:JR-East.Yokosuka.South", path.get(tokyo - 2 * step));
    var trains =
        TrainLinks.all(
            7,
            line,
            Map.of(
                "Yokosuka\tInbound",
                copy(Map.of(before, List.of(new Call(600, "Local", chiba, "1028S", false)))),
                "Yokosuka\tOutbound",
                copy(
                    Map.of(
                        "s003766",
                        List.of(new Call(620, "Local", south, "1115S", true)),
                        before,
                        List.of(new Call(623, "Local", south, "1115S", false)))),
                "SobuRapid\tOutbound",
                copy(
                    Map.of(
                        "s003766",
                        List.of(new Call(604, "Rapid", chiba, "1029F", false)),
                        next,
                        List.of(new Call(606, "Rapid", chiba, "1029F", false))))));
    assertThat(trains)
        .extracting(
            train -> train.legs().getFirst().from(),
            train -> train.legs().getLast().to(),
            train -> train.legs().size())
        .containsExactlyInAnyOrder(tuple(before, next, 2), tuple("s003766", before, 1));
  }

  private static Map<String, List<Call>> copy(Map<String, List<Call>> calls) {
    var copy = new HashMap<String, List<Call>>();
    calls.forEach((station, list) -> copy.put(station, new ArrayList<>(list)));
    return copy;
  }

  @Test
  void hannoIsVisitedInTheOrderTrainsStop() {
    var path = TrainRoute.path("25b1faa626");
    int hanno = path.indexOf("s002999");
    assertThat(List.of(path.get(hanno - 1), path.get(hanno + 1)))
        .containsExactlyInAnyOrder("s003020", "s002997");
  }

  @Test
  void everyExitIsOnItsLine() throws Exception {
    var rows =
        new ClassPathResource("odpt-exits.tsv")
            .getContentAsString(StandardCharsets.UTF_8)
            .lines()
            .filter(s -> !s.startsWith("#"))
            .map(s -> s.split("\t", -1))
            .toList();
    assertThat(rows)
        .isNotEmpty()
        .allSatisfy(
            row -> {
              if (!row[2].equals("-"))
                assertThat(TrainRoute.paths(row[0])).anyMatch(path -> path.contains(row[2]));
            });
  }
}
