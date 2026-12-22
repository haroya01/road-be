package com.haroya.road.flag;

import com.haroya.road.flag.Alight.Validation;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.function.LongFunction;
import java.util.random.RandomGenerator;

record FlagHandout(Map<String, Station> stations, LongFunction<RandomGenerator> random) {
  private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");

  FlagHandout(Map<String, Station> stations) {
    this(stations, SplittableRandom::new);
  }

  FlagHandout {
    stations = Map.copyOf(stations);
  }

  record Candidate(long id, String station, UUID author) {}

  record Recipient(
      UUID device,
      Set<UUID> blockedAuthors,
      Set<Long> receivedFlags,
      Set<String> activeOrOpenedStations) {
    boolean accepts(Candidate flag) {
      return !device.equals(flag.author)
          && !blockedAuthors.contains(flag.author)
          && !receivedFlags.contains(flag.id)
          && !activeOrOpenedStations.contains(flag.station);
    }

    long seed(long day) {
      return device.getMostSignificantBits()
          ^ Long.rotateLeft(device.getLeastSignificantBits(), 32)
          ^ day;
    }
  }

  enum Slot {
    N1,
    N2,
    F;

    boolean isNear() {
      return this != F;
    }
  }

  record Pick(long flagId, Slot slot, long expiresDay) {}

  record Result(Validation validation, List<Pick> picks) {}

  Result choose(
      Instant now, Recipient recipient, List<Alight> history, List<Candidate> candidates) {
    if (history.size() > MAX_HISTORY) return new Result(Validation.TOO_MANY, List.of());
    var valid = accepted(now, history);
    return new Result(
        Validation.VALID,
        valid.isEmpty() ? List.of() : pick(dayOf(now), recipient, valid, candidates, Map.of()));
  }

  static long dayOf(Instant now) {
    return now.atZone(TOKYO).toLocalDate().toEpochDay();
  }

  static final int MAX_HISTORY = 100;

  List<Alight> accepted(Instant now, List<Alight> history) {
    return history.stream()
        .filter(event -> Alight.validate(event, stations, now) == Validation.VALID)
        .map(event -> event.atMost(now))
        .toList();
  }

  List<Pick> pick(
      long day,
      Recipient recipient,
      List<Alight> history,
      List<Candidate> candidates,
      Map<Slot, String> taken) {
    var origins =
        history.stream()
            .sorted(Comparator.comparingLong(Alight::time).reversed())
            .map(Alight::station)
            .distinct()
            .limit(10)
            .map(stations::get)
            .toList();
    var pool = eligible(recipient, candidates, day, origins);
    var picks = new ArrayList<Pick>();
    var chosen = new ArrayList<Station>();
    for (String station : taken.values()) {
      if (stations.containsKey(station)) chosen.add(stations.get(station));
    }
    var vacant = EnumSet.allOf(Slot.class);
    vacant.removeAll(taken.keySet());
    for (boolean anywhere : new boolean[] {false, true}) {
      for (Slot slot : List.copyOf(vacant)) {
        Option next = farthest(pool, slot, chosen, anywhere);
        if (next == null) continue;
        picks.add(new Pick(next.id, slot, day + (next.near ? 7 : 30)));
        chosen.add(next.station);
        pool.remove(next);
        vacant.remove(slot);
      }
    }
    return List.copyOf(picks);
  }

  private record Option(long id, Station station, boolean near) {}

  private List<Option> eligible(
      Recipient recipient, List<Candidate> candidates, long day, List<Station> origins) {
    var shuffled = new ArrayList<Candidate>();
    for (Candidate flag : candidates) {
      if (stations.containsKey(flag.station) && recipient.accepts(flag)) {
        shuffled.add(flag);
      }
    }
    shuffled.sort(Comparator.comparingLong(Candidate::id));
    Collections.shuffle(shuffled, random.apply(recipient.seed(day)));
    var pool = new ArrayList<Option>();
    var seen = new HashSet<String>();
    for (Candidate flag : shuffled) {
      if (seen.add(flag.station)) {
        Station station = stations.get(flag.station);
        boolean near = origins.stream().anyMatch(origin -> origin.metersTo(station) <= 30_000);
        pool.add(new Option(flag.id, station, near));
      }
    }
    return pool;
  }

  private static Option farthest(
      List<Option> pool, Slot slot, List<Station> chosen, boolean anywhere) {
    Option best = null;
    double bestDistance = -1;
    for (Option option : pool) {
      if (!anywhere && option.near != slot.isNear()) {
        continue;
      }
      double nearest = Double.POSITIVE_INFINITY;
      for (Station station : chosen) {
        nearest = Math.min(nearest, station.metersTo(option.station));
      }
      if (nearest > bestDistance) {
        bestDistance = nearest;
        best = option;
      }
    }
    return best;
  }
}
