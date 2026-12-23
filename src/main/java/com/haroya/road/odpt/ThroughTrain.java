package com.haroya.road.odpt;

import com.haroya.road.odpt.TrainLinks.Train;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;

final class ThroughTrain {
  private static final int CHANGEOVER = 600;
  private static final int ROUNDING = 60;

  record Part(String line, Train train) {
    String from() {
      return train.legs().getFirst().from();
    }

    String to() {
      return train.legs().getLast().to();
    }

    int depart() {
      return train.legs().getFirst().depart();
    }

    int arrive() {
      return train.legs().getLast().arrive();
    }

    String kind() {
      return train.trainType() == null
          ? null
          : train.trainType().substring(train.trainType().lastIndexOf('.') + 1);
    }
  }

  private ThroughTrain() {}

  static List<Part> parts(Part chosen, Function<String, List<Part>> at) {
    var parts = new ArrayDeque<>(List.of(chosen));
    var lines = new HashSet<>(List.of(chosen.line()));
    var last = chosen;
    while ((last = after(last, at)) != null && lines.add(last.line())) parts.addLast(last);
    var first = chosen;
    while ((first = before(first, at)) != null && lines.add(first.line())) parts.addFirst(first);
    return List.copyOf(parts);
  }

  private static Part after(Part part, Function<String, List<Part>> at) {
    if (part.train().destination() == null || part.to().equals(part.train().destination()))
      return null;
    var joint = Joint.of(part.to(), part.train().destination(), at.apply(part.to()));
    return joint.pair(
        part, kind -> joint.next(part, kind), (other, kind) -> joint.previous(other, kind));
  }

  private static Part before(Part part, Function<String, List<Part>> at) {
    if (part.train().destination() == null || part.train().first().origin()) return null;
    var joint = Joint.of(part.from(), part.train().destination(), at.apply(part.from()));
    return joint.pair(
        part, kind -> joint.previous(part, kind), (other, kind) -> joint.next(other, kind));
  }

  private interface Step {
    Part from(Part other, Predicate<Part> kind);
  }

  private record Joint(List<Part> arrivals, List<Part> departures) {
    static Joint of(String station, String destination, List<Part> parts) {
      var bound = parts.stream().filter(p -> destination.equals(p.train().destination())).toList();
      return new Joint(
          bound.stream().filter(p -> p.to().equals(station)).toList(),
          bound.stream()
              .filter(p -> p.from().equals(station) && !p.train().first().origin())
              .toList());
    }

    Part pair(Part part, Function<Predicate<Part>, Part> step, Step back) {
      List<Predicate<Part>> kinds = List.of(p -> Objects.equals(p.kind(), part.kind()), p -> true);
      for (var kind : kinds) {
        var other = step.apply(kind);
        if (other != null && part.equals(back.from(other, kind))) return other;
      }
      return null;
    }

    Part next(Part arrival, Predicate<Part> kind) {
      return only(
          departures.stream()
              .filter(kind)
              .filter(p -> !p.line().equals(arrival.line()))
              .filter(p -> fits(arrival, p))
              .sorted(Comparator.comparingInt(Part::depart))
              .toList(),
          Part::depart);
    }

    Part previous(Part departure, Predicate<Part> kind) {
      return only(
          arrivals.stream()
              .filter(kind)
              .filter(p -> !p.line().equals(departure.line()))
              .filter(p -> fits(p, departure))
              .sorted(Comparator.comparingInt(Part::arrive).reversed())
              .toList(),
          Part::arrive);
    }

    private static boolean fits(Part arrival, Part departure) {
      int gap = departure.depart() - arrival.arrive();
      return gap >= -ROUNDING && gap <= CHANGEOVER;
    }

    private static Part only(List<Part> found, Function<Part, Integer> time) {
      if (found.isEmpty()) return null;
      boolean tied = found.size() > 1 && time.apply(found.get(0)).equals(time.apply(found.get(1)));
      return tied ? null : found.getFirst();
    }
  }
}
