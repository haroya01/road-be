package com.haroya.road.odpt;

import com.haroya.road.odpt.TrainLinks.Leg;
import com.haroya.road.odpt.TrainLinks.Train;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.jspecify.annotations.Nullable;

record Boardings(List<List<String>> paths, List<Train> trains) {
  private static final int SHORTEST_WAIT = 150;
  private static final int LONGEST_WAIT = 900;

  record Wait(String station, int seconds, @Nullable String trainType) {}

  record Boarding(
      int depart,
      int arrive,
      @Nullable String trainType,
      @Nullable String destination,
      List<Wait> waits) {}

  List<Boarding> next(String from, String to, int after, int until) {
    var path =
        paths.stream().filter(p -> p.contains(from) && p.contains(to)).findFirst().orElse(null);
    var found = new ArrayList<Boarding>();
    for (var train : trains) {
      int on = leg(train, 0, from, true);
      int off = on < 0 ? -1 : leg(train, on, to, false);
      if (off < 0) continue;
      var first = train.legs().get(on);
      if (first.depart() < after || first.depart() > until) continue;
      if (train.legs().subList(on, off).stream()
          .anyMatch(leg -> leg.leave() - leg.arrive() > LONGEST_WAIT)) continue;
      found.add(
          new Boarding(
              first.depart(),
              train.legs().get(off).arrive(),
              first.trainType(),
              train.destination(),
              path == null ? List.of() : waits(path, train, on, off)));
    }
    found.sort(Comparator.comparingInt(Boarding::depart).thenComparingInt(Boarding::arrive));
    return List.copyOf(found);
  }

  private static int leg(Train train, int start, String station, boolean leaving) {
    for (int i = start; i < train.legs().size(); i++) {
      var leg = train.legs().get(i);
      if (station.equals(leaving ? leg.from() : leg.to())) return i;
    }
    return -1;
  }

  private List<Wait> waits(List<String> path, Train train, int on, int off) {
    var waits = new ArrayList<Wait>();
    for (var leg : train.legs().subList(on, off)) {
      if (leg.leave() - leg.arrive() < SHORTEST_WAIT) continue;
      int from = path.indexOf(leg.from());
      int at = path.indexOf(leg.to());
      if (from < 0 || at < 0) continue;
      trains.stream()
          .filter(other -> other != train)
          .filter(
              other -> {
                var before = passing(path, other, from, at > from);
                var after = passing(path, other, at, at > from);
                return before != null
                    && after != null
                    && before.second() > leg.depart()
                    && after.second() < leg.leave();
              })
          .findFirst()
          .ifPresent(
              other ->
                  waits.add(
                      new Wait(
                          leg.to(),
                          leg.leave() - leg.arrive(),
                          passing(path, other, at, at > from).trainType())));
    }
    return List.copyOf(waits);
  }

  private record Passing(double second, @Nullable String trainType) {}

  private static @Nullable Passing passing(
      List<String> path, Train train, int station, boolean ahead) {
    for (Leg leg : train.legs()) {
      int from = path.indexOf(leg.from());
      int to = path.indexOf(leg.to());
      if (from < 0 || to < 0 || from == to || to > from != ahead) continue;
      if (from == station) return new Passing(leg.depart(), leg.trainType());
      if (ahead ? from < station && station < to : to < station && station < from)
        return new Passing(
            leg.depart() + (double) (leg.arrive() - leg.depart()) * (station - from) / (to - from),
            leg.trainType());
    }
    return null;
  }
}
