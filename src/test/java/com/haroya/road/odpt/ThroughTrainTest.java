package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.odpt.ThroughTrain.Part;
import com.haroya.road.odpt.TrainLinks.Call;
import com.haroya.road.odpt.TrainLinks.Leg;
import com.haroya.road.odpt.TrainLinks.Train;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class ThroughTrainTest {
  private static Part part(
      String line,
      long id,
      String from,
      int depart,
      String to,
      int arrive,
      String type,
      String end) {
    return part(line, id, from, depart, to, arrive, type, end, false);
  }

  private static Part part(
      String line,
      long id,
      String from,
      int depart,
      String to,
      int arrive,
      String type,
      String end,
      boolean origin) {
    var call = new Call(depart / 60, type, null, null, origin);
    var leg = new Leg(from, to, depart, arrive, arrive + 30, type);
    return new Part(line, new Train(id, type, end, List.of(leg), call, call));
  }

  private static List<Long> joined(Part chosen, Part... others) {
    var all = Stream.concat(Stream.of(chosen), Stream.of(others)).distinct().toList();
    return ThroughTrain.parts(chosen, station -> all).stream().map(p -> p.train().id()).toList();
  }

  private final Part tama =
      part("tama", 1, "karakida", 0, "yurigaoka", 1000, "Express", "shinjuku");
  private final Part odawara =
      part("odawara", 2, "yurigaoka", 1060, "shinjuku", 3000, "Express", "shinjuku");

  @Test
  void theSameTrainOnTheNextLineFollowsAndTheOneBeforeLeads() {
    var later = part("odawara", 3, "yurigaoka", 1500, "shinjuku", 3400, "Express", "shinjuku");
    var local = part("odawara", 4, "yurigaoka", 1000, "shinjuku", 4000, "Local", "shinjuku");
    var away = part("odawara", 5, "yurigaoka", 1010, "odawara", 4000, "Express", "odawara");
    assertThat(joined(tama, later, local, away, odawara)).containsExactly(1L, 2L);
    assertThat(joined(odawara, tama, away)).containsExactly(1L, 2L);
  }

  @Test
  void aTrainThatStartsOrEndsThereIsNotJoined() {
    var starts =
        part("odawara", 6, "yurigaoka", 1060, "shinjuku", 3000, "Express", "shinjuku", true);
    assertThat(joined(tama, starts)).containsExactly(1L);
    assertThat(joined(starts, tama)).containsExactly(6L);
    var ends = part("tama", 7, "karakida", 0, "yurigaoka", 1000, "Express", "yurigaoka");
    assertThat(joined(ends, odawara)).containsExactly(7L);
  }

  @Test
  void nothingIsGuessedWhenTwoFitOrTheWaitIsLong() {
    var twin = part("other", 8, "yurigaoka", 1060, "shinjuku", 3000, "Express", "shinjuku");
    var far = part("odawara", 9, "yurigaoka", 1601, "shinjuku", 3000, "Express", "shinjuku");
    var local = part("odawara", 10, "yurigaoka", 1060, "shinjuku", 3000, "Local", "shinjuku");
    assertThat(joined(tama, odawara, twin)).containsExactly(1L);
    assertThat(joined(tama, far)).containsExactly(1L);
    assertThat(joined(tama, local)).containsExactly(1L, 10L);
  }

  @Test
  void threeLinesMakeOneTrain() {
    var chiyoda = part("chiyoda", 11, "ayase", 0, "uehara", 1000, "Local", "karakida");
    var middle = part("odawara", 12, "uehara", 1030, "yurigaoka", 2000, "Local", "karakida");
    var end = part("tama", 13, "yurigaoka", 2060, "karakida", 3000, "Local", "karakida");
    for (var chosen : List.of(chiyoda, middle, end)) {
      assertThat(joined(chosen, Stream.of(chiyoda, middle, end).toArray(Part[]::new)))
          .containsExactly(11L, 12L, 13L);
    }
  }

  @Test
  void trainsOfAnotherOperatorAreJoinedInTheOrderTheyCome() {
    var one = part("hanzomon", 21, "otemachi", 0, "shibuya", 1000, "TokyoMetro.Local", "chuo");
    var two = part("hanzomon", 22, "otemachi", 200, "shibuya", 1180, "TokyoMetro.Local", "chuo");
    var express = part("denentoshi", 23, "shibuya", 990, "chuo", 3000, "Tokyu.Express", "chuo");
    var local = part("denentoshi", 24, "shibuya", 1200, "chuo", 4000, "Tokyu.Local", "chuo");
    assertThat(joined(one, two, express, local)).containsExactly(21L, 23L);
    assertThat(joined(two, one, express, local)).containsExactly(22L, 24L);
    assertThat(joined(one, two, express)).containsExactly(21L, 23L);
    assertThat(joined(two, one, express)).containsExactly(22L);
  }
}
