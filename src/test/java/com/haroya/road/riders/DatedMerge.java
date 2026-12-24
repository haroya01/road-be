package com.haroya.road.riders;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

final class DatedMerge {
  static final int DAYS = 10;
  private static final int SAME_TRAIN_MINUTES = 1;
  private static final int GAPS = 6;

  record Sighting(long day, int minute, String grade, boolean chosen) {}

  record Departure(int minute, int days, String grade) {}

  record Band(String band, String state, Integer perHour) {}

  record Table(int days, List<Departure> departures, List<Band> bands) {}

  private static final class Train {
    final List<Sighting> seen = new ArrayList<>();
    final Set<Long> days = new HashSet<>();

    int first() {
      return seen.getFirst().minute;
    }

    boolean takes(Sighting next, double window) {
      return next.minute - first() < window
          && !days.contains(next.day)
          && seen.stream().allMatch(s -> compatible(s.grade, next.grade));
    }

    void add(Sighting next) {
      seen.add(next);
      days.add(next.day);
    }
  }

  private DatedMerge() {}

  static Table table(List<Sighting> sightings) {
    var byDay = new TreeMap<Long, List<Sighting>>();
    for (var sighting : sightings)
      byDay.computeIfAbsent(sighting.day, k -> new ArrayList<>()).add(sighting);
    var trains = new ArrayList<Sighting>();
    byDay.values().forEach(day -> trains.addAll(distinct(day)));
    var departures = new ArrayList<Departure>();
    var bands = new ArrayList<Band>();
    for (var band : RideBand.values()) {
      var inside = trains.stream().filter(s -> RideBand.of(s.minute) == band).toList();
      if (inside.isEmpty()) continue;
      Double gap = gap(inside);
      if (byDay.size() < DAYS || gap == null) {
        bands.add(new Band(band.id, "collecting", null));
        continue;
      }
      var merged = merge(inside, gap);
      if (blurred(merged, gap)) {
        bands.add(new Band(band.id, "frequent", perHour(inside)));
        continue;
      }
      bands.add(new Band(band.id, "times", null));
      for (var train : merged)
        if (train.days.size() > 1)
          departures.add(
              new Departure(
                  train.seen.get(train.seen.size() / 10).minute,
                  train.days.size(),
                  grade(train.seen)));
    }
    departures.sort(Comparator.comparingInt(Departure::minute));
    return new Table(byDay.size(), List.copyOf(departures), List.copyOf(bands));
  }

  private static List<Sighting> distinct(List<Sighting> day) {
    var sorted = day.stream().sorted(Comparator.comparingInt(Sighting::minute)).toList();
    var kept = new ArrayList<Sighting>();
    for (var next : sorted) {
      var last = kept.isEmpty() ? null : kept.getLast();
      if (last != null
          && next.minute - last.minute <= SAME_TRAIN_MINUTES
          && compatible(last.grade, next.grade)) {
        if (last.grade.isEmpty() || (next.chosen && !last.chosen))
          kept.set(kept.size() - 1, new Sighting(last.day, last.minute, next.grade, next.chosen));
      } else kept.add(next);
    }
    return kept;
  }

  private static Double gap(List<Sighting> inside) {
    var gaps = new ArrayList<Integer>();
    for (int i = 1; i < inside.size(); i++) {
      if (inside.get(i).day == inside.get(i - 1).day)
        gaps.add(inside.get(i).minute - inside.get(i - 1).minute);
    }
    if (gaps.size() < GAPS) return null;
    gaps.sort(null);
    return Math.max(1d, gaps.get(gaps.size() / 5));
  }

  private static List<Train> merge(List<Sighting> inside, double gap) {
    var trains = new ArrayList<Train>();
    for (var next :
        inside.stream()
            .sorted(Comparator.comparingInt(Sighting::minute).thenComparingLong(Sighting::day))
            .toList()) {
      Train match = null;
      for (int i = trains.size() - 1; i >= 0 && match == null; i--) {
        var train = trains.get(i);
        if (next.minute - train.first() >= gap) break;
        if (train.takes(next, gap * 0.75)) match = train;
      }
      if (match == null) trains.add(match = new Train());
      match.add(next);
    }
    return trains;
  }

  private static boolean blurred(List<Train> trains, double gap) {
    int late = 0, joined = 0, close = 0;
    for (int i = 0; i < trains.size(); i++) {
      var train = trains.get(i);
      if (train.seen.size() > 1) {
        joined += train.seen.size();
        late += (int) train.seen.stream().filter(s -> s.minute - train.first() > gap * 0.4).count();
      }
      if (i > 0
          && train.first() - trains.get(i - 1).first() < gap * 0.6
          && compatible(train.seen.getFirst().grade, trains.get(i - 1).seen.getFirst().grade))
        close++;
    }
    return joined == 0 || late > joined * 0.12 || close > Math.max(1, trains.size() - 1) * 0.12;
  }

  private static Integer perHour(List<Sighting> inside) {
    Map<Long, Integer> counts = new HashMap<>();
    for (var s : inside) counts.merge(s.day * 100 + s.minute / 60, 1, Integer::sum);
    var sorted = counts.values().stream().sorted(Comparator.reverseOrder()).toList();
    return sorted.get(Math.min(1, sorted.size() - 1));
  }

  private static boolean compatible(String a, String b) {
    return a.isEmpty() || b.isEmpty() || a.equals(b);
  }

  private static String grade(List<Sighting> seen) {
    return seen.stream()
        .filter(s -> !s.grade.isEmpty())
        .max(Comparator.comparing(Sighting::chosen))
        .map(Sighting::grade)
        .orElse(null);
  }
}
