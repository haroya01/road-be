package com.haroya.road.riders;

import com.haroya.road.riders.Surveys.Left;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.jspecify.annotations.Nullable;

final class SurveyTable {
  static final int START = 3 * 60, END = 27 * 60;
  private static final int SAME_TRAIN_MINUTES = 3;

  record Departure(int minute, int days, @Nullable String grade, String lastSeen) {}

  record Direction(String toward, String day, List<Departure> departures) {}

  record Edit(String toward, String day, int minute, String grade, @Nullable Integer fixed) {}

  record Edited(Departure seen, @Nullable Edit edit) {
    boolean hidden() {
      return edit != null && edit.fixed == null;
    }

    int minute() {
      return edit == null || edit.fixed == null ? seen.minute : edit.fixed;
    }
  }

  private SurveyTable() {}

  static List<Direction> directions(List<Left> seen) {
    var directions = new ArrayList<Direction>();
    for (int from = 0, to; from < seen.size(); from = to) {
      var first = seen.get(from);
      to = from + 1;
      while (to < seen.size()
          && seen.get(to).toward().equals(first.toward())
          && seen.get(to).dayKind().equals(first.dayKind())) to++;
      directions.add(
          new Direction(first.toward(), first.dayKind(), departures(seen.subList(from, to))));
    }
    return List.copyOf(directions);
  }

  static List<Direction> shown(List<Left> seen, List<Edit> edits) {
    return directions(seen).stream()
        .map(
            d ->
                new Direction(
                    d.toward,
                    d.day,
                    edited(d, edits).stream()
                        .filter(e -> !e.hidden())
                        .map(
                            e ->
                                new Departure(
                                    e.minute(), e.seen.days, e.seen.grade, e.seen.lastSeen))
                        .sorted(Comparator.comparingInt(Departure::minute))
                        .toList()))
        .filter(d -> !d.departures.isEmpty())
        .toList();
  }

  static List<Edited> edited(Direction direction, List<Edit> edits) {
    var departures = direction.departures;
    var found = new Edit[departures.size()];
    var moved = new ArrayList<Edit>();
    for (var edit : edits) {
      if (!edit.toward.equals(direction.toward) || !edit.day.equals(direction.day)) continue;
      boolean exact = false;
      for (int i = 0; i < found.length; i++) {
        if (departures.get(i).minute != edit.minute || !sameGrade(departures.get(i), edit))
          continue;
        found[i] = edit;
        exact = true;
      }
      if (!exact) moved.add(edit);
    }
    for (var edit : moved) {
      int nearest = -1;
      for (int i = 0; i < found.length; i++)
        if (found[i] == null
            && sameGrade(departures.get(i), edit)
            && away(departures.get(i), edit) <= SAME_TRAIN_MINUTES
            && (nearest < 0 || away(departures.get(i), edit) < away(departures.get(nearest), edit)))
          nearest = i;
      if (nearest >= 0) found[nearest] = edit;
    }
    var edited = new ArrayList<Edited>();
    for (int i = 0; i < found.length; i++) edited.add(new Edited(departures.get(i), found[i]));
    return edited;
  }

  private static int away(Departure departure, Edit edit) {
    return Math.abs(departure.minute - edit.minute);
  }

  private static boolean sameGrade(Departure departure, Edit edit) {
    return departure.grade == null || edit.grade.isEmpty() || departure.grade.equals(edit.grade);
  }

  private static List<Departure> departures(List<Left> seen) {
    var trains = new ArrayList<List<Left>>();
    for (var next : seen) {
      var train =
          trains.stream()
              .filter(t -> next.minute() - t.getFirst().minute() <= SAME_TRAIN_MINUTES)
              .filter(t -> t.stream().noneMatch(s -> s.day().equals(next.day())))
              .filter(
                  t ->
                      t.stream()
                          .allMatch(
                              s ->
                                  s.grade().isEmpty()
                                      || next.grade().isEmpty()
                                      || s.grade().equals(next.grade())))
              .findFirst();
      if (train.isPresent()) train.get().add(next);
      else trains.add(new ArrayList<>(List.of(next)));
    }
    return trains.stream()
        .map(
            t ->
                new Departure(
                    t.getFirst().minute(),
                    t.size(),
                    t.stream().map(Left::grade).filter(g -> !g.isEmpty()).findFirst().orElse(null),
                    YearMonth.from(
                            t.stream().map(Left::day).max(LocalDate::compareTo).orElseThrow())
                        .toString()))
        .toList();
  }
}
