package com.haroya.road.odpt;

import com.haroya.road.odpt.TrainLinks.Train;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.ToIntFunction;

final class ThroughTrain {
  private static final int CHANGEOVER = 600;

  record Part(String line, Train train) {}

  private ThroughTrain() {}

  static List<Part> parts(Part chosen, Function<String, List<Part>> at) {
    var parts = new ArrayDeque<>(List.of(chosen));
    var lines = new HashSet<>(List.of(chosen.line()));
    for (var last = chosen; last != null; last = after(last, at)) {
      if (last == chosen) continue;
      if (!lines.add(last.line())) break;
      parts.addLast(last);
    }
    for (var first = chosen; first != null; first = before(first, at)) {
      if (first == chosen) continue;
      if (!lines.add(first.line())) break;
      parts.addFirst(first);
    }
    return List.copyOf(parts);
  }

  private static Part after(Part part, Function<String, List<Part>> at) {
    var last = part.train().legs().getLast();
    if (last.to().equals(part.train().destination())) return null;
    return nearest(
        part,
        at.apply(last.to()).stream()
            .filter(p -> !p.train().first().origin())
            .filter(p -> p.train().legs().getFirst().from().equals(last.to()))
            .toList(),
        p -> p.train().legs().getFirst().depart() - last.arrive());
  }

  private static Part before(Part part, Function<String, List<Part>> at) {
    if (part.train().first().origin()) return null;
    var first = part.train().legs().getFirst();
    return nearest(
        part,
        at.apply(first.from()).stream()
            .filter(p -> p.train().legs().getLast().to().equals(first.from()))
            .toList(),
        p -> first.depart() - p.train().legs().getLast().arrive());
  }

  private static Part nearest(Part part, List<Part> others, ToIntFunction<Part> gap) {
    var found =
        others.stream()
            .filter(p -> !p.line().equals(part.line()))
            .filter(
                p ->
                    part.train().destination() != null
                        && part.train().destination().equals(p.train().destination()))
            .filter(p -> gap.applyAsInt(p) >= 0 && gap.applyAsInt(p) <= CHANGEOVER)
            .sorted(Comparator.comparingInt(gap))
            .toList();
    var same =
        found.stream()
            .filter(p -> Objects.equals(p.train().trainType(), part.train().trainType()))
            .toList();
    if (same.isEmpty()) return found.size() == 1 ? found.getFirst() : null;
    boolean tied = same.size() > 1 && gap.applyAsInt(same.get(0)) == gap.applyAsInt(same.get(1));
    return tied ? null : same.getFirst();
  }
}
