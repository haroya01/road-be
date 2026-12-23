package com.haroya.road.odpt;

import com.haroya.road.odpt.StationData.Destination;
import com.haroya.road.odpt.TrainLinks.Leg;
import com.haroya.road.odpt.TrainLinks.Train;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

final class ReachTrains {
  private static final int EARLY = 60;
  private static final int LATE = 420;

  private record Section(String operator, String line, Train train) {
    Leg start() {
      return train.legs().getFirst();
    }

    Leg end() {
      return train.legs().getLast();
    }
  }

  private final List<Section> sections = new ArrayList<>();
  private final Map<List<String>, Map<String, Integer>> places = new IdentityHashMap<>();

  void add(String operator, String line, List<Train> trains) {
    for (var train : trains)
      if (!train.legs().isEmpty()) sections.add(new Section(operator, line, train));
  }

  int into(ReachGraph.Builder graph) {
    var next = through();
    var followers = Collections.<Section>newSetFromMap(new IdentityHashMap<>());
    followers.addAll(next.values());
    for (var section : sections) {
      if (followers.contains(section)) continue;
      int train = graph.train(section.train().trainType());
      for (var part = section; part != null; part = next.get(part)) {
        var following = next.get(part);
        for (var leg : part.train().legs()) {
          int arrive = leg.arrive();
          if (following != null && leg == part.end())
            arrive = Math.min(arrive, following.start().depart());
          graph.leg(train, leg.depart(), arrive, path(graph, part.line(), leg), true, true);
        }
      }
    }
    return next.size();
  }

  private int path(ReachGraph.Builder graph, String line, Leg leg) {
    var order =
        TrainRoute.paths(line).stream()
            .filter(path -> path.contains(leg.from()) && path.contains(leg.to()))
            .findFirst()
            .orElseThrow();
    var index =
        places.computeIfAbsent(
            order,
            k -> {
              var map = new HashMap<String, Integer>();
              for (int i = 0; i < order.size(); i++) map.put(order.get(i), i);
              return map;
            });
    int from = index.get(leg.from());
    int to = index.get(leg.to());
    int step = Integer.signum(to - from);
    var hops = new ArrayList<String>();
    for (int i = from; i != to; i += step) {
      String a = order.get(i);
      String b = order.get(i + step);
      hops.add(line + "|" + (a.compareTo(b) < 0 ? a + "|" + b : b + "|" + a));
    }
    return graph.path(
        graph.node(leg.from(), line, ""), graph.node(leg.to(), line, ""), List.copyOf(hops));
  }

  private Map<Section, Section> through() {
    var starts = new HashMap<String, List<Section>>();
    for (var section : sections)
      if (!section.train().first().origin())
        starts.computeIfAbsent(section.start().from(), k -> new ArrayList<>()).add(section);
    starts.values().forEach(list -> list.sort(Comparator.comparingInt(s -> s.start().depart())));
    var joined = new IdentityHashMap<Section, Section>();
    var taken = Collections.<Section>newSetFromMap(new IdentityHashMap<>());
    sections.stream()
        .sorted(Comparator.comparingInt(section -> section.end().arrive()))
        .forEach(
            section -> {
              String border = section.end().to();
              var last = section.train().last();
              if (last.destination() == null || border.equals(last.destination().stationId()))
                return;
              for (var start : starts.getOrDefault(border, List.of())) {
                int wait = start.start().depart() - section.end().arrive();
                if (wait < -EARLY) continue;
                if (wait > LATE) break;
                if (start.line().equals(section.line())
                    || taken.contains(start)
                    || !same(section, start)) continue;
                joined.put(section, start);
                taken.add(start);
                break;
              }
            });
    return joined;
  }

  private static boolean same(Section section, Section start) {
    var from = section.train().last();
    var to = start.train().first();
    if (from.number() != null && to.number() != null) {
      if (from.number().equals(to.number())) return true;
      if (section.operator().equals(start.operator())) return false;
    }
    return to.destination() != null && place(from.destination()).equals(place(to.destination()));
  }

  private static String place(Destination destination) {
    return destination.stationId() == null ? destination.code() : destination.stationId();
  }
}
