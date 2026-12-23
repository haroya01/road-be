package com.haroya.road.odpt;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.common.ApiException;
import com.haroya.road.support.TestClock;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PublishedTest {
  static final Instant NOW = Instant.parse("2026-12-22T09:00:00Z");
  final TestClock clock = new TestClock();
  final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
  final AtomicInteger loads = new AtomicInteger();

  Published published(Supplier<byte[]> source) {
    clock.set(NOW);
    return new Published(
        () -> {
          loads.incrementAndGet();
          return source.get();
        },
        clock,
        Instant.parse("2027-03-12T15:00:00Z"),
        pool);
  }

  static String text(Published.Page page) {
    return new String(page.body(false), UTF_8);
  }

  @AfterEach
  void close() {
    pool.shutdownNow();
  }

  @Test
  void aThousandReadersShareOneLoadAndOneBody() throws Exception {
    var board = published(() -> "board".repeat(100).getBytes(UTF_8));
    var first = board.get();
    var barrier = new CyclicBarrier(1000);
    var readers = new ArrayList<Future<Published.Page>>();
    for (int i = 0; i < 1000; i++)
      readers.add(
          pool.submit(
              () -> {
                barrier.await(10, TimeUnit.SECONDS);
                return board.get();
              }));
    for (var reader : readers) assertThat(reader.get(10, TimeUnit.SECONDS)).isSameAs(first);
    assertThat(loads).hasValue(1);
    try (var gzip = new GZIPInputStream(new ByteArrayInputStream(first.body(true)))) {
      assertThat(gzip.readAllBytes()).isEqualTo(first.body(false));
    }
  }

  @Test
  void aQuickRefreshIsWaitedForAndASlowOneIsNot() throws Exception {
    var slow = new CountDownLatch(1);
    var board =
        published(
            () -> {
              if (loads.get() == 3) await(slow);
              return ("v" + loads.get()).getBytes(UTF_8);
            });
    assertThat(text(board.get())).isEqualTo("v1");
    clock.set(NOW.plusSeconds(6));
    assertThat(text(board.get())).isEqualTo("v2");
    clock.set(NOW.plusSeconds(12));
    long start = System.nanoTime();
    assertThat(text(board.get())).isEqualTo("v2");
    assertThat(System.nanoTime() - start).isBetween(1_000_000_000L, 4_000_000_000L);
    slow.countDown();
  }

  @Test
  void aStuckProviderNeverHoldsMoreThanAFewReaders() throws Exception {
    var stuck = new CountDownLatch(1);
    var board =
        published(
            () -> {
              await(stuck);
              return "late".getBytes(UTF_8);
            });
    var waiting = new ArrayList<Future<Published.Page>>();
    for (int i = 0; i < Published.WAITING; i++) waiting.add(pool.submit(board::get));
    while (loads.get() == 0) Thread.sleep(5);
    Thread.sleep(200);
    assertThatThrownBy(board::get).isInstanceOf(ApiException.class);
    stuck.countDown();
    for (var reader : waiting) assertThat(text(reader.get(10, TimeUnit.SECONDS))).isEqualTo("late");
    assertThat(loads).hasValue(1);
  }

  @Test
  void aFailedRefreshKeepsTheLastBoardForAMinuteOnly() {
    var board =
        published(
            () -> {
              if (loads.get() > 1) throw OdptError.UNAVAILABLE.exception();
              return "kept".getBytes(UTF_8);
            });
    board.get();
    clock.set(NOW.plusSeconds(59));
    assertThat(text(board.get())).isEqualTo("kept");
    clock.set(NOW.plusSeconds(60));
    assertThatThrownBy(board::get).isInstanceOf(ApiException.class);
  }

  @Test
  void aBoardMadeBeforeTheDataPeriodEndsIsNotServedAfterIt() {
    var board = published(() -> ("v" + loads.get()).getBytes(UTF_8));
    clock.set(Instant.parse("2027-03-12T14:59:58Z"));
    assertThat(text(board.get())).isEqualTo("v1");
    clock.set(Instant.parse("2027-03-12T15:00:00Z"));
    assertThat(text(board.get())).isEqualTo("v2");
  }

  @Test
  void fareQuestionsToTheProviderAreCapped() {
    clock.set(NOW);
    var budget = new CallBudget(clock, OdptRelay.FARES_PER_MINUTE, 3000);
    for (int i = 0; i < OdptRelay.FARES_PER_MINUTE; i++) budget.take();
    assertThatThrownBy(budget::take).isInstanceOf(ApiException.class);
    clock.set(NOW.plusSeconds(60));
    budget.take();
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await(20, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
