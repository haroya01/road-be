package com.haroya.road.odpt;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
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

  private record Question(String origin, String home, int dwell, int access) {}

  private static final class Results {
    final ReachTimetables.Key key;
    final ReachCache<Question, Kept> answers = new ReachCache<>(KEPT);
    final ReachCache<String, ReachScan.Usual> usual = new ReachCache<>(KEPT);

    Results(ReachTimetables.Key key) {
      this.key = key;
    }
  }

  private record Kept(int time, ReachScan.Result result) {
    boolean holds(int at) {
      return !result.stations().isEmpty() && at >= time && at < result.next();
    }
  }

  private final ReachTimetables timetables;
  private final Clock clock;
  private final CallBudget budget;
  private final Semaphore scans = new Semaphore(2, true);
  private @Nullable Results results;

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
    var cache = results(current.key());
    var question = new Question(origin, home, dwell, access);
    var result =
        cache
            .answers
            .get(question, kept -> kept.holds(at), () -> scan(cache, question, network.graph(), at))
            .result();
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

  private synchronized Results results(ReachTimetables.Key key) {
    if (results == null || !results.key.equals(key)) results = new Results(key);
    return results;
  }

  private Kept scan(Results cache, Question question, ReachGraph graph, int time) {
    scans.acquireUninterruptibly();
    try {
      var origin = question.origin();
      if (graph.stationIndex.containsKey(origin)) budget.take();
      var usual = cache.usual.get(origin, value -> true, () -> ReachScan.usual(graph, origin));
      return new Kept(
          time,
          ReachScan.of(
              graph, origin, question.home(), time, question.dwell(), question.access(), usual));
    } finally {
      scans.release();
    }
  }
}
