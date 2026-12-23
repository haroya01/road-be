package com.haroya.road.odpt;

import com.haroya.road.odpt.TrainLinks.Call;
import com.haroya.road.odpt.TrainLinks.Leg;
import com.haroya.road.odpt.TrainLinks.Train;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class LoopLinks {
  private static final int LATE = 10;
  private static final int DWELL = 30;

  private final List<String> order;
  private final List<List<Call>> board;
  private final int[] rides;
  private final int[][] next;
  private final boolean[][] followed;

  private LoopLinks(List<String> order, Map<String, List<Call>> calls) {
    this.order = order;
    board =
        order.stream()
            .map(
                station ->
                    calls.getOrDefault(station, List.of()).stream()
                        .sorted(Comparator.comparingInt(Call::minute))
                        .toList())
            .toList();
    rides = new int[order.size()];
    next = board.stream().map(row -> new int[row.size()]).toArray(int[][]::new);
    followed = board.stream().map(row -> new boolean[row.size()]).toArray(boolean[][]::new);
    for (int at = 0; at < order.size(); at++) {
      Arrays.fill(next[at], -1);
      rides[at] = LATE;
    }
    for (int at = 0; at < order.size(); at++) link(at, true);
    for (int at = 0; at < order.size(); at++) link(at, false);
  }

  static List<Train> all(
      long firstId, List<String> ring, Map<String, Map<String, List<Call>>> directions) {
    var trains = new ArrayList<Train>();
    for (String direction : directions.keySet().stream().sorted().toList()) {
      var calls = directions.get(direction);
      int turn = turn(ring, calls);
      if (turn == 0) continue;
      new LoopLinks(turn > 0 ? ring : ring.reversed(), calls)
          .trains(firstId + trains.size(), trains);
    }
    return List.copyOf(trains);
  }

  private static int turn(List<String> ring, Map<String, List<Call>> calls) {
    var minutes = new HashMap<String, Map<Integer, Integer>>();
    for (int at = 0; at < ring.size(); at++)
      for (var call : calls.getOrDefault(ring.get(at), List.of()))
        if (call.number() != null)
          minutes.computeIfAbsent(call.number(), k -> new HashMap<>()).put(at, call.minute());
    int votes = 0;
    for (var stops : minutes.values())
      for (var stop : stops.entrySet()) {
        Integer after = stops.get((stop.getKey() + 1) % ring.size());
        if (after == null || Math.abs(after - stop.getValue()) > LATE) continue;
        votes += Integer.signum(after - stop.getValue());
      }
    return Integer.signum(votes);
  }

  private void link(int at, boolean numbered) {
    int to = (at + 1) % order.size();
    var calls = board.get(at);
    var after = board.get(to);
    for (int i = 0; i < calls.size(); i++) {
      var call = calls.get(i);
      if (next[at][i] >= 0 || (numbered ? call.number() == null : ends(call, to))) continue;
      for (int k = 0; k < after.size(); k++) {
        int ride = after.get(k).minute() - call.minute();
        if (ride > LATE) break;
        if (ride < 1 || followed[to][k]) continue;
        if (numbered
            ? !call.number().equals(after.get(k).number())
            : after.get(k).origin() || (ride < rides[at] && rides[at] < LATE)) continue;
        next[at][i] = k;
        followed[to][k] = true;
        rides[at] = Math.min(rides[at], ride);
        break;
      }
    }
  }

  private boolean ends(Call call, int to) {
    return call.destination() != null && order.get(to).equals(call.destination().stationId());
  }

  private void trains(long firstId, List<Train> trains) {
    long id = firstId;
    for (int start = 0; start < order.size(); start++)
      for (int k = 0; k < board.get(start).size(); k++) {
        if (followed[start][k]) continue;
        var legs = new ArrayList<Leg>();
        int at = start;
        int i = k;
        while (next[at][i] >= 0) {
          int to = (at + 1) % order.size();
          int leave = board.get(to).get(next[at][i]).minute() * 60;
          legs.add(leg(at, board.get(at).get(i), leave));
          i = next[at][i];
          at = to;
        }
        var last = board.get(at).get(i);
        if (ends(last, (at + 1) % order.size())) legs.add(leg(at, last, Integer.MAX_VALUE));
        if (legs.isEmpty()) continue;
        var first = board.get(start).get(k);
        var destination = last.destination();
        trains.add(
            new Train(
                id++,
                first.trainType(),
                destination == null ? null : destination.stationId(),
                List.copyOf(legs),
                first,
                last));
      }
  }

  private Leg leg(int at, Call call, int leave) {
    int depart = call.minute() * 60;
    int arrive = Math.min(depart + rides[at] * 60 - DWELL, leave);
    return new Leg(
        order.get(at),
        order.get((at + 1) % order.size()),
        depart,
        arrive,
        leave == Integer.MAX_VALUE ? arrive : leave,
        call.trainType());
  }
}
