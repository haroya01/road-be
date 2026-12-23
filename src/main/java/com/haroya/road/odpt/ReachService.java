package com.haroya.road.odpt;

import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

@Service
class ReachService {
  static final int KEPT = 32;
  static final int PER_MINUTE = 120;
  static final int PER_DAY = 20_000;

  record Answer(
      LocalDate serviceDay,
      int time,
      int next,
      boolean estimated,
      Set<String> lines,
      List<ReachNetwork.Source> sources,
      Map<String, ReachScan.Place> stations,
      Map<String, ReachScan.Track> tracks) {}

  private record Question(
      ReachTimetables.Key timetables, String origin, String home, int dwell, int access) {}

  private record Start(ReachTimetables.Key timetables, String origin) {}

  private record Kept(int time, ReachScan.Result result) {
    boolean holds(int at) {
      return at >= time && at < result.next();
    }
  }

  private final ReachTimetables timetables;
  private final Clock clock;
  private final CallBudget budget;
  private final Map<Question, Kept> kept = new LinkedHashMap<>(16, 0.75f, true);
  private final Map<Start, ReachScan.Usual> usual = new LinkedHashMap<>(16, 0.75f, true);

  ReachService(ReachTimetables timetables, Clock clock) {
    this.timetables = timetables;
    this.clock = clock;
    budget = new CallBudget(clock, PER_MINUTE, PER_DAY);
  }

  Answer answer(String origin, String home, @Nullable Integer time, int dwell, int access) {
    var now = clock.instant();
    var day = ServiceDay.at(now);
    int at = time == null ? day.second(now) : time;
    var current = timetables.at(day);
    var network = current.network();
    var result =
        result(new Question(current.key(), origin, home, dwell, access), network.graph(), at);
    return new Answer(
        day.date(),
        at,
        result.next(),
        true,
        result.lines(),
        network.sources(result.lines()),
        result.stations(),
        result.tracks());
  }

  private synchronized ReachScan.Result result(Question question, ReachGraph graph, int time) {
    kept.keySet().removeIf(other -> !other.timetables().equals(question.timetables()));
    var old = kept.get(question);
    if (old != null && old.holds(time)) return old.result();
    if (graph.stationIndex.containsKey(question.origin())) budget.take();
    var result =
        ReachScan.of(
            graph,
            question.origin(),
            question.home(),
            time,
            question.dwell(),
            question.access(),
            usual(question, graph));
    if (result.stations().isEmpty()) return result;
    kept.put(question, new Kept(time, result));
    if (kept.size() > KEPT) kept.remove(kept.keySet().iterator().next());
    return result;
  }

  private ReachScan.@Nullable Usual usual(Question question, ReachGraph graph) {
    usual.keySet().removeIf(other -> !other.timetables().equals(question.timetables()));
    var start = new Start(question.timetables(), question.origin());
    var found = usual.computeIfAbsent(start, key -> ReachScan.usual(graph, key.origin()));
    if (usual.size() > KEPT) usual.remove(usual.keySet().iterator().next());
    return found;
  }
}
