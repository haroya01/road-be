package com.haroya.road.riders;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.riders.SurveyTable.Edit;
import com.haroya.road.riders.Surveys.Left;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

class SurveyTableTest {
  private static Left left(int minute, String grade) {
    return new Left("b", "weekday", LocalDate.of(2026, 12, 21), minute, grade, "");
  }

  private static Edit edit(int minute, String grade, Integer fixed) {
    return new Edit("b", "weekday", minute, grade, fixed);
  }

  private static List<Integer> shown(List<Edit> edits, Left... seen) {
    var sorted = Arrays.stream(seen).sorted(Comparator.comparingInt(Left::minute)).toList();
    return SurveyTable.shown(sorted, edits).stream()
        .flatMap(d -> d.departures().stream())
        .map(SurveyTable.Departure::minute)
        .toList();
  }

  @Test
  void hidesOrMovesOnlyTheChosenTrain() {
    Left[] seen = {left(481, ""), left(483, ""), left(495, "")};
    assertThat(shown(List.of(), seen)).containsExactly(481, 483, 495);
    assertThat(shown(List.of(edit(481, "", null)), seen)).containsExactly(483, 495);
    assertThat(shown(List.of(edit(481, "", 485)), seen)).containsExactly(483, 485, 495);
    assertThat(shown(List.of(edit(481, "", null)), seen[0])).isEmpty();
    assertThat(shown(List.of(new Edit("c", "weekday", 481, "", null)), seen)).hasSize(3);
    assertThat(shown(List.of(new Edit("b", "holiday", 481, "", null)), seen)).hasSize(3);
  }

  @Test
  void anEditFollowsItsTrainWhenAnEarlierSightingMovesTheMinute() {
    var hidden = List.of(edit(483, "", null));
    assertThat(shown(hidden, left(481, ""), left(495, ""))).containsExactly(495);
    assertThat(shown(hidden, left(479, ""), left(495, ""))).containsExactly(479, 495);
    assertThat(
            shown(List.of(edit(483, "", null), edit(481, "", 480)), left(481, ""), left(482, "")))
        .containsExactly(480);
  }

  @Test
  void trainsOfAnotherTypeAtTheSameMinuteAreLeftAlone() {
    assertThat(shown(List.of(edit(481, "急行", null)), left(481, "各停"))).containsExactly(481);
    assertThat(shown(List.of(edit(481, "急行", null)), left(481, "急行"))).isEmpty();
  }
}
