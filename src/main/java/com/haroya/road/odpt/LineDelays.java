package com.haroya.road.odpt;

import com.haroya.road.odpt.TrainBoard.Batch;
import com.haroya.road.odpt.TrainBoard.Train;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

final class LineDelays {
  record Estimate(
      String line,
      String railway,
      String railDirection,
      boolean estimated,
      Instant asOf,
      Instant validUntil,
      int trainCount,
      int delayCount,
      Double medianSeconds,
      Integer q25Seconds,
      Integer q75Seconds,
      Integer p90Seconds,
      Double delayedRatio,
      Integer maxSeconds,
      String status,
      String trend,
      String reason) {
    private static Estimate unknown(
        Route route, Instant at, Instant until, int trainCount, int delayCount, String reason) {
      return new Estimate(
          route.line(),
          route.railway(),
          route.direction(),
          true,
          at,
          until,
          trainCount,
          delayCount,
          null,
          null,
          null,
          null,
          null,
          null,
          "unknown",
          "unknown",
          reason);
    }
  }

  private static final Set<String> DIRECTIONS =
      Set.of(
          "odpt.RailDirection:Inbound", "odpt.RailDirection:Outbound",
          "odpt.RailDirection:Northbound", "odpt.RailDirection:Southbound",
          "odpt.RailDirection:Eastbound", "odpt.RailDirection:Westbound",
          "odpt.RailDirection:InnerLoop", "odpt.RailDirection:OuterLoop");

  private record Route(String line, String railway, String direction) {
    static Route of(Train row) {
      String direction = row.railDirection();
      if (direction == null || direction.isBlank())
        direction = TrainRoute.direction(row.line(), row.from(), row.to());
      else if (!DIRECTIONS.contains(direction)) direction = null;
      return new Route(row.line(), row.railway(), direction);
    }
  }

  private static final class Group {
    private final Map<String, Train> rows = new HashMap<>();
    private final Set<String> conflicts = new HashSet<>();

    void add(Train row) {
      String number = row.number();
      var previous = rows.get(number);
      if (previous == null || row.positionAt().isAfter(previous.positionAt())) {
        rows.put(number, row);
        conflicts.remove(number);
      } else if (row.positionAt().equals(previous.positionAt()) && !row.equals(previous)) {
        conflicts.add(number);
      }
    }

    List<Train> identified() {
      rows.keySet().removeAll(conflicts);
      return List.copyOf(rows.values());
    }
  }

  private static final int LIFETIME = FeedTime.TRAIN_LIFETIME;
  private static final int STATUS_GAP = 300;
  private final Map<Route, Window> windows = new LinkedHashMap<>();

  synchronized List<Estimate> current(Instant now) {
    return windows.values().stream()
        .map(window -> window.latest)
        .filter(Objects::nonNull)
        .filter(e -> !now.isBefore(e.asOf()) && now.isBefore(e.validUntil()))
        .toList();
  }

  synchronized void expire(Instant now) {
    windows.values().removeIf(window -> window.expire(now));
  }

  synchronized List<Estimate> update(Batch batch) {
    Instant now = batch.fetched();
    var groups = new LinkedHashMap<Route, Group>();
    for (var row : batch.items()) {
      if (row.number().isBlank()
          || row.number().length() > 64
          || row.railway() == null
          || row.positionAt().isAfter(now)
          || !now.isBefore(expiry(row))) continue;
      groups.computeIfAbsent(Route.of(row), k -> new Group()).add(row);
    }
    expire(now);
    var result = new ArrayList<Estimate>();
    boolean incomplete = batch.items().size() >= 2000 || batch.dropped().containsKey("limit");
    groups.forEach(
        (route, group) -> {
          var rows = group.identified();
          if (rows.isEmpty()) {
            windows.remove(route);
            return;
          }
          var window = windows.computeIfAbsent(route, k -> new Window());
          var newest = rows.stream().max(Comparator.comparing(Train::positionAt)).orElseThrow();
          if (window.last != null && !newest.positionAt().isAfter(window.last)) return;
          window.latest = window.add(route, rows, newest, incomplete);
          result.add(window.latest);
        });
    return List.copyOf(result);
  }

  private static Instant expiry(Train row) {
    return FeedTime.earlier(row.validUntil(), row.positionAt().plusSeconds(LIFETIME));
  }

  private static boolean validDelay(Train row) {
    return "odptTrain".equals(row.sourceKind())
        && "run".equals(row.delayScope())
        && row.positionAt().equals(row.delayAt())
        && row.delaySeconds() != null
        && row.delaySeconds() >= 0
        && row.delaySeconds() <= 86400;
  }

  private record Segment(String from, String to) {}

  private static String reason(
      Route route, List<Train> rows, List<Train> valid, boolean incomplete) {
    if (incomplete) return "incomplete";
    if (route.direction() == null) return "unknownDirection";
    if (valid.size() < 5) return "tooFewTrains";
    if (valid.size() * 5 < rows.size() * 4) return "lowCoverage";
    var positions = valid.stream().map(t -> new Segment(t.from(), t.to())).distinct().toList();
    for (var a : positions)
      for (var b : positions) {
        if (!a.from().equals(b.from())
            && !a.from().equals(b.to())
            && !b.from().equals(a.to())
            && (a.to() == null || !a.to().equals(b.to()))
            && !TrainRoute.adjacent(route.line(), a.from(), b.from())) return null;
      }
    return "limitedArea";
  }

  private static double median(int[] sorted) {
    return (sorted[(sorted.length - 1) / 2] + sorted[sorted.length / 2]) / 2d;
  }

  private static int percentile(int[] sorted, int percent) {
    return sorted[(sorted.length * percent - 1) / 100];
  }

  private record Distribution(
      double medianSeconds,
      int q25Seconds,
      int q75Seconds,
      int p90Seconds,
      double delayedRatio,
      int maxSeconds) {
    static Distribution of(Map<String, Integer> values) {
      int[] sorted = values.values().stream().mapToInt(Integer::intValue).sorted().toArray();
      double delayedRatio =
          Arrays.stream(sorted).filter(d -> d >= 180).count() / (double) sorted.length;
      return new Distribution(
          median(sorted),
          percentile(sorted, 25),
          percentile(sorted, 75),
          percentile(sorted, 90),
          delayedRatio,
          sorted[sorted.length - 1]);
    }

    String candidateStatus() {
      if (medianSeconds >= 180 && delayedRatio >= 0.5) return "delayed";
      if (p90Seconds >= 180 || q75Seconds - q25Seconds >= 180) return "variable";
      return "normal";
    }
  }

  private record Frame(Instant at, Map<String, Integer> values, boolean majority) {}

  private static final class Window {
    private final ArrayDeque<Frame> frames = new ArrayDeque<>();
    private final Map<String, Instant> previous = new HashMap<>();
    private Estimate latest;
    private Instant last;
    private String day;
    private String candidate;
    private Instant countedAt;
    private String trend;

    boolean expire(Instant now) {
      if (latest != null && !now.isBefore(latest.validUntil())) latest = null;
      Instant oldestValidIssue = now.minusSeconds(LIFETIME);
      if (!oldestValidIssue.isBefore(last.plusSeconds(LIFETIME))) resetTrend();
      return !oldestValidIssue.isBefore(last.plusSeconds(STATUS_GAP));
    }

    Estimate add(Route route, List<Train> rows, Train newest, boolean incomplete) {
      Instant at = newest.positionAt();
      if (!Objects.equals(day, newest.serviceDay())) reset();
      if (last != null && !at.isBefore(last.plusSeconds(LIFETIME))) resetTrend();
      if (countedAt != null && at.isAfter(countedAt.plusSeconds(STATUS_GAP))) {
        candidate = null;
        countedAt = null;
      }
      last = at;
      day = newest.serviceDay();
      Instant until =
          rows.stream().map(LineDelays::expiry).min(Comparator.naturalOrder()).orElseThrow();
      var valid =
          rows.stream()
              .filter(LineDelays::validDelay)
              .filter(row -> Objects.equals(day, row.serviceDay()))
              .toList();
      var failure = reason(route, rows, valid, incomplete);
      if (failure != null) {
        reset();
        return Estimate.unknown(route, at, until, rows.size(), valid.size(), failure);
      }
      var frame = observe(at, valid);
      var distribution = Distribution.of(frame.values());
      String candidateStatus = distribution.candidateStatus();
      while (!frames.isEmpty() && frames.getFirst().at().isBefore(at.minusSeconds(240)))
        frames.removeFirst();
      frames.addLast(frame);
      String status = "unknown";
      String confirmed = "unknown";
      if (frame.majority()) {
        if (candidateStatus.equals(candidate)) status = candidateStatus;
        candidate = candidateStatus;
        countedAt = at;
        String change = change(at, frame.values());
        if (change.equals(trend)) confirmed = change;
        trend = change;
      } else if (latest != null && at.isBefore(latest.validUntil())) {
        if (candidateStatus.equals(latest.status())) status = candidateStatus;
        confirmed = latest.trend();
      }
      return new Estimate(
          route.line(),
          route.railway(),
          route.direction(),
          true,
          at,
          until,
          rows.size(),
          valid.size(),
          distribution.medianSeconds(),
          distribution.q25Seconds(),
          distribution.q75Seconds(),
          distribution.p90Seconds(),
          distribution.delayedRatio(),
          distribution.maxSeconds(),
          status,
          confirmed,
          null);
    }

    private Frame observe(Instant at, List<Train> valid) {
      var values = new HashMap<String, Integer>();
      int fresh = 0;
      for (var row : valid) {
        values.put(row.number(), row.delaySeconds());
        var prior = previous.get(row.number());
        if (prior == null || row.positionAt().isAfter(prior)) {
          previous.put(row.number(), row.positionAt());
          fresh++;
        }
      }
      previous.keySet().retainAll(values.keySet());
      return new Frame(at, values, fresh * 2 > valid.size());
    }

    private void reset() {
      candidate = null;
      countedAt = null;
      resetTrend();
    }

    private void resetTrend() {
      frames.clear();
      previous.clear();
      trend = null;
    }

    private String change(Instant at, Map<String, Integer> values) {
      Instant target = at.minusSeconds(180);
      var first =
          frames.stream()
              .filter(Frame::majority)
              .filter(frame -> !frame.at().isAfter(at.minusSeconds(150)))
              .min(Comparator.comparing(frame -> Duration.between(frame.at(), target).abs()))
              .orElse(null);
      if (first == null) return "unknown";
      var paired = new ArrayList<Integer>();
      int crossings = 0;
      for (var entry : first.values().entrySet()) {
        String number = entry.getKey();
        if (!frames.stream()
            .filter(f -> f.at().isAfter(first.at()))
            .allMatch(f -> f.values().containsKey(number))) continue;
        int before = entry.getValue();
        int after = values.get(number);
        paired.add(after - before);
        crossings += (after >= 180 ? 1 : 0) - (before >= 180 ? 1 : 0);
      }
      int count = paired.size();
      if (count < 5 || count * 10 < 7 * Math.min(first.values().size(), values.size()))
        return "unknown";
      double delta = median(paired.stream().mapToInt(Integer::intValue).sorted().toArray());
      if (delta >= 120 && crossings * 5 >= count) return "worsening";
      if (delta <= -120 && crossings * 5 <= -count) return "recovering";
      return "steady";
    }
  }
}
