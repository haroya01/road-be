package com.haroya.road.riders;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.SortedMap;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

final class Merge {
  static final int DAYS = 10;
  static final String OBSERVED = "days";
  private static final String GAP = "gap";
  private static final String HOUR = "hour";
  private static final int SAME_TRAIN_MINUTES = 1;
  private static final int GAPS = 6;

  record Sighting(int minute, String grade, boolean chosen) {}

  record Tally(String measure, String band, int amount) {}

  record Day(List<Sighting> trains, Map<Tally, Integer> tallies) {}

  record Seen(int minute, String grade, int days) {}

  record Departure(int minute, int days, @Nullable String grade) {}

  record Band(String band, String state, @Nullable Integer perHour) {}

  record Table(int days, List<Departure> departures, List<Band> bands) {}

  static final Table EMPTY = new Table(0, List.of(), List.of());

  static final class Folded {
    private final List<Seen> seen = new ArrayList<>();
    private final Map<Tally, Integer> tallies = new HashMap<>();

    void add(Seen next) {
      seen.add(next);
    }

    void add(Tally tally, int count) {
      tallies.merge(tally, count, Integer::sum);
    }

    private int days() {
      return tallies.getOrDefault(new Tally(OBSERVED, "", 0), 0);
    }

    private NavigableMap<Integer, Integer> amounts(String measure, RideBand band) {
      var amounts = new TreeMap<Integer, Integer>();
      tallies.forEach(
          (tally, count) -> {
            if (tally.measure.equals(measure) && tally.band.equals(band.id))
              amounts.put(tally.amount, count);
          });
      return amounts;
    }
  }

  private static final class Overlaps {
    private final Map<Integer, Integer> gaps;
    private final Map<Integer, Integer> minutes = new HashMap<>();
    private final Map<Integer, Double> rates = new HashMap<>();

    Overlaps(List<Seen> inside, Map<Integer, Integer> gaps) {
      this.gaps = gaps;
      for (var s : inside) minutes.merge(s.minute, s.days, Integer::sum);
    }

    double between(Seen a, Seen b) {
      int apart = b.minute - a.minute;
      if (apart <= SAME_TRAIN_MINUTES || !gaps.containsKey(apart)) return 0;
      return rates.computeIfAbsent(apart, this::rate) * a.days * b.days;
    }

    private double rate(int apart) {
      double pairs = 0;
      for (var entry : minutes.entrySet())
        pairs += (double) entry.getValue() * minutes.getOrDefault(entry.getKey() + apart, 0);
      return gaps.get(apart) / pairs;
    }
  }

  private static final class Train {
    final List<Seen> seen = new ArrayList<>();
    int total;

    int first() {
      return seen.getFirst().minute;
    }

    long room(Seen next, double window, int observed, Overlaps overlaps) {
      if (next.minute - first() >= window
          || !seen.stream().allMatch(s -> compatible(s.grade, next.grade))) return 0;
      long shared = Math.round(seen.stream().mapToDouble(s -> overlaps.between(s, next)).sum());
      long before = shared == 0 ? next.days : Math.max(0, next.days - shared) / (shared + 1);
      return Math.min(before, observed - total);
    }

    void add(Seen next, int count) {
      seen.add(new Seen(next.minute, next.grade, count));
      total += count;
    }

    int minute() {
      int before = total / 10;
      for (var s : seen) {
        if (before < s.days) return s.minute;
        before -= s.days;
      }
      throw new IllegalStateException();
    }
  }

  private Merge() {}

  static Day day(List<Sighting> sightings) {
    var trains = distinct(sightings);
    var tallies = new HashMap<Tally, Integer>();
    tallies.put(new Tally(OBSERVED, "", 0), 1);
    var hours = new TreeMap<Integer, Integer>();
    for (int i = 0; i < trains.size(); i++) {
      int minute = trains.get(i).minute;
      hours.merge(minute / 60, 1, Integer::sum);
      if (i == 0) continue;
      int before = trains.get(i - 1).minute;
      var band = RideBand.of(minute);
      if (RideBand.of(before) == band)
        tallies.merge(new Tally(GAP, band.id, minute - before), 1, Integer::sum);
    }
    hours.forEach(
        (hour, count) ->
            tallies.merge(new Tally(HOUR, RideBand.of(hour * 60).id, count), 1, Integer::sum));
    return new Day(trains, tallies);
  }

  static Table table(Folded folded) {
    int days = folded.days();
    var departures = new ArrayList<Departure>();
    var bands = new ArrayList<Band>();
    for (var band : RideBand.values()) {
      var inside = folded.seen.stream().filter(s -> RideBand.of(s.minute) == band).toList();
      if (inside.isEmpty()) continue;
      var gaps = folded.amounts(GAP, band);
      Double gap = gap(gaps);
      if (days < DAYS || gap == null) {
        bands.add(new Band(band.id, "collecting", null));
        continue;
      }
      var merged = merge(inside, gap, days, new Overlaps(inside, gaps));
      if (blurred(merged, gap)) {
        bands.add(new Band(band.id, "frequent", perHour(folded.amounts(HOUR, band))));
        continue;
      }
      bands.add(new Band(band.id, "times", null));
      for (var train : merged)
        if (train.total > 1)
          departures.add(new Departure(train.minute(), train.total, grade(train.seen)));
    }
    departures.sort(Comparator.comparingInt(Departure::minute));
    return new Table(days, List.copyOf(departures), List.copyOf(bands));
  }

  private static List<Sighting> distinct(List<Sighting> day) {
    var sorted =
        day.stream()
            .sorted(
                Comparator.comparingInt(Sighting::minute)
                    .thenComparing(Sighting::grade)
                    .thenComparing(Sighting::chosen))
            .toList();
    var kept = new ArrayList<Sighting>();
    for (var next : sorted) {
      var last = kept.isEmpty() ? null : kept.getLast();
      if (last != null
          && next.minute - last.minute <= SAME_TRAIN_MINUTES
          && compatible(last.grade, next.grade)) {
        if (last.grade.isEmpty() || (next.chosen && !last.chosen))
          kept.set(kept.size() - 1, new Sighting(last.minute, next.grade, next.chosen));
      } else kept.add(next);
    }
    return kept;
  }

  private static @Nullable Double gap(SortedMap<Integer, Integer> gaps) {
    int total = gaps.values().stream().mapToInt(Integer::intValue).sum();
    if (total < GAPS) return null;
    int before = total / 5;
    for (var entry : gaps.entrySet()) {
      if (before < entry.getValue()) return Math.max(1d, entry.getKey());
      before -= entry.getValue();
    }
    throw new IllegalStateException();
  }

  private static List<Train> merge(List<Seen> inside, double gap, int days, Overlaps overlaps) {
    var trains = new ArrayList<Train>();
    for (var next :
        inside.stream()
            .sorted(Comparator.comparingInt(Seen::minute).thenComparing(Seen::grade))
            .toList()) {
      int left = next.days;
      for (int i = trains.size() - 1; i >= 0 && left > 0; i--) {
        var train = trains.get(i);
        if (next.minute - train.first() >= gap) break;
        int taken = (int) Math.min(left, train.room(next, gap * 0.75, days, overlaps));
        if (taken <= 0) continue;
        train.add(next, taken);
        left -= taken;
      }
      if (left == 0) continue;
      var train = new Train();
      train.add(next, left);
      trains.add(train);
    }
    return trains;
  }

  private static boolean blurred(List<Train> trains, double gap) {
    int late = 0, joined = 0, close = 0;
    for (int i = 0; i < trains.size(); i++) {
      var train = trains.get(i);
      if (train.total > 1) {
        joined += train.total;
        for (var s : train.seen) if (s.minute - train.first() > gap * 0.4) late += s.days;
      }
      if (i > 0
          && train.first() - trains.get(i - 1).first() < gap * 0.6
          && compatible(train.seen.getFirst().grade, trains.get(i - 1).seen.getFirst().grade))
        close++;
    }
    return joined == 0 || late > joined * 0.12 || close > Math.max(1, trains.size() - 1) * 0.12;
  }

  private static Integer perHour(NavigableMap<Integer, Integer> trains) {
    var most = trains.lastEntry();
    var next = trains.lowerEntry(most.getKey());
    return most.getValue() > 1 || next == null ? most.getKey() : next.getKey();
  }

  private static boolean compatible(String a, String b) {
    return a.isEmpty() || b.isEmpty() || a.equals(b);
  }

  private static @Nullable String grade(List<Seen> seen) {
    return seen.stream().map(Seen::grade).filter(g -> !g.isEmpty()).findFirst().orElse(null);
  }
}
