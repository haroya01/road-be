package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.odpt.StationData.Destination;
import com.haroya.road.odpt.TrainLinks.Call;
import com.haroya.road.odpt.TrainLinks.Leg;
import com.haroya.road.odpt.TrainLinks.Train;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LoopLinksTest {
  private static final List<String> RING = List.of("a", "b", "c", "d");

  private static void run(
      Map<String, List<Call>> board, int start, int minute, int stops, String number, String end) {
    var destination = end == null ? null : new Destination("odpt.Station:Test." + end, end);
    for (int i = 0; i < stops; i++)
      board
          .computeIfAbsent(RING.get((start + i) % RING.size()), k -> new ArrayList<>())
          .add(new Call(minute + 3 * i, "Local", destination, number, i == 0 && start == 1));
  }

  private static List<String> stops(Train train) {
    return train.legs().stream().map(Leg::to).toList();
  }

  @Test
  void aTrainGoesRoundUnderANewNumberAndEndsAtItsDestination() {
    var board = new HashMap<String, List<Call>>();
    run(board, 0, 600, 4, "1", null);
    run(board, 0, 612, 3, "2", "d");
    run(board, 1, 640, 2, "3", "d");
    var trains = LoopLinks.all(10, RING, Map.of("Outer", board));
    assertThat(trains).hasSize(2);
    assertThat(stops(trains.getFirst())).containsExactly("b", "c", "d", "a", "b", "c", "d");
    assertThat(stops(trains.getLast())).containsExactly("c", "d");
    assertThat(trains).extracting(Train::id).containsExactly(10L, 11L);
    assertThat(trains.getFirst().legs().getLast().arrive()).isEqualTo(618 * 60 + 150);
  }

  @Test
  void theOtherWayRunsBackwards() {
    var board = new HashMap<String, List<Call>>();
    for (int i = 0; i < 4; i++)
      board.put(RING.get(3 - i), List.of(new Call(600 + 3 * i, "Local", null, "1", false)));
    var trains = LoopLinks.all(1, RING, Map.of("Inner", board));
    assertThat(trains).hasSize(1);
    assertThat(stops(trains.getFirst())).containsExactly("c", "b", "a");
  }

  @Test
  void onlyTheLoopIsARing() {
    assertThat(TrainRoute.ring("72d0b41dc2")).hasSize(30).doesNotHaveDuplicates();
    assertThat(TrainRoute.ring("655f3e84e3")).isEmpty();
  }
}
