package com.haroya.road.odpt;

import com.haroya.road.odpt.StationData.Destination;
import com.haroya.road.odpt.TrainLinks.Leg;
import com.haroya.road.odpt.TrainLinks.Train;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

final class ReachTrains {
  private static final int EARLY = 60;
  private static final int LATE = 420;
  private static final int DWELL = 30;

  private record Section(String operator, String line, Train train) {
    Leg start() {
      return train.legs().getFirst();
    }

    Leg end() {
      return train.legs().getLast();
    }

    boolean cutShort() {
      return end().depart() != train.last().minute() * 60;
    }
  }

  private final List<Section> sections = new ArrayList<>();
  private final Set<String> flagged = new HashSet<>();
  private final IdentityHashMap<Section, Leg> bridges = new IdentityHashMap<>();
  private final IdentityHashMap<List<String>, Map<String, Integer>> places =
      new IdentityHashMap<>();

  void add(String operator, String line, List<Train> trains) {
    for (var train : trains) {
      if (!train.legs().isEmpty()) sections.add(new Section(operator, line, train));
      if (train.first().origin()) flagged.add(operator);
    }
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
        var bridge = bridges.get(part);
        if (bridge != null)
          graph.leg(
              train,
              bridge.depart(),
              bridge.arrive(),
              path(graph, part.line(), bridge),
              true,
              true);
      }
    }
    return next.size();
  }

  private int path(ReachGraph.Builder graph, String line, Leg leg) {
    if (!TrainRoute.ring(line).isEmpty())
      return graph.path(
          graph.node(leg.from(), line, ""),
          graph.node(leg.to(), line, ""),
          List.of(hop(line, leg.from(), leg.to())));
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
      hops.add(hop(line, a, b));
    }
    return graph.path(
        graph.node(leg.from(), line, ""), graph.node(leg.to(), line, ""), List.copyOf(hops));
  }

  private static String hop(String line, String a, String b) {
    return line + "|" + (a.compareTo(b) < 0 ? a + "|" + b : b + "|" + a);
  }

  private IdentityHashMap<Section, Section> through() {
    var starts = new HashMap<String, List<Section>>();
    for (var section : sections)
      if (!section.train().first().origin())
        starts.computeIfAbsent(section.start().from(), k -> new ArrayList<>()).add(section);
    starts.values().forEach(list -> list.sort(Comparator.comparingInt(s -> s.start().depart())));
    var ends =
        sections.stream()
            .filter(ReachTrains::goesOn)
            .sorted(Comparator.comparingInt(section -> section.end().arrive()))
            .toList();
    var joined = new IdentityHashMap<Section, Section>();
    var taken = Collections.<Section>newSetFromMap(new IdentityHashMap<>());
    for (var same :
        List.<BiPredicate<Section, Section>>of(ReachTrains::sameNumber, this::renumbered)) {
      for (var section : ends) {
        if (joined.containsKey(section)) continue;
        for (var start : starts.getOrDefault(section.end().to(), List.of())) {
          int wait = start.start().depart() - section.end().arrive();
          if (wait < -EARLY) continue;
          if (wait > LATE) break;
          if (start.line().equals(section.line())
              || taken.contains(start)
              || !same.test(section, start)) continue;
          joined.put(section, start);
          taken.add(start);
          break;
        }
      }
      for (var section : ends)
        if (!joined.containsKey(section) && section.cutShort())
          bridge(section, starts, same, joined, taken);
    }
    return joined;
  }

  private void bridge(
      Section section,
      Map<String, List<Section>> starts,
      BiPredicate<Section, Section> same,
      IdentityHashMap<Section, Section> joined,
      Set<Section> taken) {
    var end = section.end();
    int depart = section.train().last().minute() * 60;
    for (var path : TrainRoute.paths(section.line())) {
      int before = path.indexOf(end.from());
      int at = path.indexOf(end.to());
      if (before < 0 || at < 0) continue;
      int step = Integer.signum(at - before);
      for (int gap = 1; at + step * gap >= 0 && at + step * gap < path.size(); gap++) {
        String to = path.get(at + step * gap);
        for (var start : starts.getOrDefault(to, List.of())) {
          int ride = start.start().depart() - depart;
          if (ride < Math.max(60, 36 * gap)) continue;
          if (ride > 120 * gap + 480) break;
          if (start.line().equals(section.line())
              || taken.contains(start)
              || !section.operator().equals(start.operator())
              || !sameEnd(section, start)
              || !(sameNumber(section, start) || (gap == 1 && same.test(section, start)))) continue;
          int arrive = start.start().depart() - DWELL;
          bridges.put(section, new Leg(end.to(), to, depart, arrive, arrive, end.trainType()));
          joined.put(section, start);
          taken.add(start);
          return;
        }
      }
    }
  }

  private static boolean goesOn(Section section) {
    var destination = section.train().last().destination();
    return destination != null && !section.end().to().equals(destination.stationId());
  }

  private static boolean sameNumber(Section section, Section start) {
    String number = section.train().last().number();
    return number != null && number.equals(start.train().first().number());
  }

  private boolean renumbered(Section section, Section start) {
    var from = section.train().last();
    var to = start.train().first();
    if (section.operator().equals(start.operator())
        && from.number() != null
        && to.number() != null
        && !flagged.contains(section.operator())) return false;
    return sameEnd(section, start);
  }

  private static boolean sameEnd(Section section, Section start) {
    var to = start.train().first().destination();
    return to != null && place(section.train().last().destination()).equals(place(to));
  }

  private static String place(Destination destination) {
    return destination.stationId() == null ? destination.code() : destination.stationId();
  }
}
