package com.haroya.road.odpt;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class ReachServiceTest {
  private static final int EIGHT = 8 * 3600;
  private final ReachTimetables tables = mock(ReachTimetables.class);
  private final ReachService service =
      new ReachService(tables, Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC));

  private static ReachTimetables.Current timetable(String version) {
    var builder = new ReachGraph.Builder();
    int a = builder.node("a", "red", "");
    int b = builder.node("b", "red", "");
    int outward = builder.path(a, b, List.of("red|a|b"));
    int back = builder.path(b, a, List.of("red|a|b"));
    builder.leg(builder.train(null), EIGHT, EIGHT + 600, outward, true, true);
    builder.leg(builder.train(null), EIGHT + 1800, EIGHT + 2400, outward, true, true);
    builder.leg(builder.train(null), EIGHT + 3600, EIGHT + 4200, back, true, true);
    var key = new ReachTimetables.Key("2026-12-01", version, Map.of());
    return new ReachTimetables.Current(key, new ReachNetwork(spy(builder.build()), List.of()));
  }

  private ReachService.Answer answer(int time, int dwell) {
    return service.answer("a", "a", time, dwell, 0);
  }

  private static void pause(ReachGraph graph, CountDownLatch entered, CountDownLatch finish) {
    doAnswer(
            call -> {
              entered.countDown();
              assertThat(finish.await(10, SECONDS)).isTrue();
              return call.callRealMethod();
            })
        .when(graph)
        .lines(anyInt());
  }

  @Test
  void twoDifferentQuestionsCanRunWhileACachedAnswerRemainsAvailable() throws Exception {
    var current = timetable("one");
    when(tables.at(any())).thenReturn(current);
    var cached = answer(EIGHT - 60, 0);
    var graph = current.network().graph();
    var entered = new CountDownLatch(2);
    var finish = new CountDownLatch(1);
    pause(graph, entered, finish);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var first = pool.submit(() -> answer(EIGHT - 60, 1));
      var second = pool.submit(() -> answer(EIGHT - 60, 2));
      try {
        assertThat(entered.await(5, SECONDS)).isTrue();
        var hit = pool.submit(() -> answer(EIGHT - 30, 0));
        assertThat(hit.get(5, SECONDS).stations()).isSameAs(cached.stations());
      } finally {
        finish.countDown();
      }
      assertThat(first.get(5, SECONDS).stations()).containsKey("b");
      assertThat(second.get(5, SECONDS).stations()).containsKey("b");
    }
  }

  @Test
  void waitingReadersCheckTheirOwnDepartureWindowAndShareOneScan() throws Exception {
    var current = timetable("one");
    when(tables.at(any())).thenReturn(current);
    var graph = current.network().graph();
    var entered = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    pause(graph, entered, finish);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var first = pool.submit(() -> answer(EIGHT - 60, 0));
      var readers = new ArrayList<Future<ReachService.Answer>>();
      try {
        assertThat(entered.await(5, SECONDS)).isTrue();
        for (int i = 0; i < ReachService.PER_MINUTE + 1; i++)
          readers.add(pool.submit(() -> answer(EIGHT - 1, 0)));
      } finally {
        finish.countDown();
      }
      var before = first.get(5, SECONDS);
      for (var reader : readers) {
        var answer = reader.get(5, SECONDS);
        assertThat(answer.time()).isEqualTo(EIGHT - 1);
        assertThat(answer.stations()).isSameAs(before.stations());
      }
    }
    assertThat(answer(EIGHT, 0).stations().get("b").arrival()).isEqualTo(EIGHT + 2400);
    assertThat(answer(EIGHT - 61, 0).stations().get("b").arrival()).isEqualTo(EIGHT + 600);
    verify(graph, times(3)).lines(anyInt());
  }

  @Test
  void aPreviousTimetableFinishingLateCannotReplaceANewerAnswer() throws Exception {
    var old = timetable("one");
    var latest = timetable("two");
    when(tables.at(any())).thenReturn(old).thenReturn(latest);
    var entered = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    pause(old.network().graph(), entered, finish);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var pending = pool.submit(() -> answer(EIGHT - 60, 0));
      ReachService.Answer current;
      try {
        assertThat(entered.await(5, SECONDS)).isTrue();
        current = pool.submit(() -> answer(EIGHT - 60, 0)).get(5, SECONDS);
      } finally {
        finish.countDown();
      }
      assertThat(pending.get(5, SECONDS).stations()).isNotSameAs(current.stations());
      assertThat(answer(EIGHT - 60, 0).stations()).isSameAs(current.stations());
    }
  }

  @Test
  void failedAndEmptyAnswersDoNotPreventAnotherScanOrEvictUsefulResults() {
    var current = timetable("one");
    when(tables.at(any())).thenReturn(current);
    var graph = current.network().graph();
    doThrow(new IllegalStateException()).doCallRealMethod().when(graph).lines(anyInt());
    assertThatThrownBy(() -> answer(EIGHT - 60, 0)).isInstanceOf(IllegalStateException.class);
    var first = answer(EIGHT - 60, 0);
    var second = answer(EIGHT - 60, 1);
    for (int i = 2; i < ReachService.KEPT; i++) answer(EIGHT - 60, i);
    for (int i = 0; i < 2; i++)
      assertThat(service.answer("a", "missing", EIGHT - 60, 0, 0).stations()).isEmpty();
    assertThat(answer(EIGHT - 60, 0).stations()).isSameAs(first.stations());
    answer(EIGHT - 60, ReachService.KEPT);
    assertThat(answer(EIGHT - 60, 1).stations()).isNotSameAs(second.stations());
    verify(graph, times(ReachService.KEPT + 5)).lines(anyInt());
  }
}
