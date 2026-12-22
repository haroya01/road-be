package com.haroya.road.odpt;

import com.haroya.road.odpt.DelayStep.Key;
import com.haroya.road.odpt.TrainBoard.Train;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class DelaySteps {
  static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
  private static final Duration GAP = Duration.ofMinutes(10);

  private record Run(String railway, String direction, String number) {}

  private record Seen(String station, Integer before, int here, Instant at) {}

  private final Map<Run, Seen> seen = new HashMap<>();

  Map<Key, Integer> update(List<Train> trains, Instant now) {
    seen.values().removeIf(last -> last.at().plus(GAP).isBefore(now));
    var mixed = mixed(trains);
    var steps = new HashMap<Key, Integer>();
    var local = now.atZone(TOKYO);
    for (var train : trains) {
      if (train.number().isBlank()
          || train.delaySeconds() == null
          || train.trainType() == null
          || !mixed.contains(train.railway())) continue;
      String direction = train.railDirection() == null ? "" : train.railDirection();
      var run = new Run(train.railway(), direction, train.number());
      var last = seen.get(run);
      if (last != null && !train.positionAt().isAfter(last.at())) continue;
      int here = train.delaySeconds() / 60;
      boolean moved = last != null && !last.station().equals(train.from());
      if (moved && last.before() != null)
        steps.merge(
            new Key(
                local.toLocalDate(),
                (byte) local.getHour(),
                train.railway(),
                direction,
                train.trainType(),
                last.station(),
                last.before().shortValue(),
                (short) last.here()),
            1,
            Integer::sum);
      Integer before = last == null ? null : moved ? (Integer) last.here() : last.before();
      seen.put(run, new Seen(train.from(), before, here, train.positionAt()));
    }
    return steps;
  }

  private static Set<String> mixed(List<Train> trains) {
    var types = new HashMap<String, String>();
    var mixed = new HashSet<String>();
    for (var train : trains) {
      if (train.railway() == null || train.trainType() == null) continue;
      String first = types.putIfAbsent(train.railway(), train.trainType());
      if (first != null && !first.equals(train.trainType())) mixed.add(train.railway());
    }
    return mixed;
  }
}
