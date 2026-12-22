package com.haroya.road.find;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
class ChallengeCleanupTest {
  @Autowired JdbcTemplate jdbc;
  @Autowired ScheduledTaskHolder tasks;

  private FixedDelayTask scheduledCleanup() {
    var jobs =
        tasks.getScheduledTasks().stream()
            .map(task -> task.getTask())
            .filter(
                job ->
                    job.getRunnable().toString().equals(ChallengeCleanup.class.getName() + ".run"))
            .toList();
    assertThat(jobs).singleElement().isInstanceOf(FixedDelayTask.class);
    return (FixedDelayTask) jobs.getFirst();
  }

  @Test
  void cleanupDoesNotRunDuringZeroSqlContract(
      @Autowired QueryContracts contracts, @Autowired TaskScheduler scheduler) throws Exception {
    var cleanup = scheduledCleanup();
    var run = new FutureTask<>(cleanup.getRunnable(), null);
    var id = UUID.randomUUID().toString();
    jdbc.update(
        "insert into attest_challenges (challenge_hash, expires_at) values (unhex(sha2(?,256)), ?)",
        id,
        LocalDateTime.of(2000, 1, 1, 0, 0));
    try {
      contracts.capture(
          "config-entry",
          () -> {
            var job =
                scheduler.scheduleWithFixedDelay(
                    run, Instant.now().plusMillis(1), cleanup.getIntervalDuration());
            try {
              if (!job.isCancelled()) run.get(10, TimeUnit.SECONDS);
              return null;
            } finally {
              job.cancel(false);
            }
          });
      assertThat(run.isDone()).isFalse();
    } finally {
      jdbc.update("delete from attest_challenges where challenge_hash = unhex(sha2(?,256))", id);
    }
  }

  @Test
  @Transactional
  void deletesOneBoundedBatchOldestFirstIncludingTheExpiryBoundary(
      @Autowired TestClock clock, @Autowired ChallengeCleanup cleanup) {
    var task = scheduledCleanup();
    assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ofMinutes(3));
    assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofSeconds(10));
    var now = Instant.parse("2026-12-22T01:02:03Z");
    clock.set(now);
    var cutoff = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
    var rows =
        IntStream.rangeClosed(-1000, 1)
            .mapToObj(i -> new Object[] {UUID.randomUUID().toString(), cutoff.plusSeconds(i)})
            .toList();
    jdbc.batchUpdate(
        "insert into attest_challenges (challenge_hash, expires_at) values (unhex(sha2(?,256)), ?)",
        rows);
    cleanup.run();
    assertThat(remaining(cutoff)).containsExactly(cutoff, cutoff.plusSeconds(1));
    cleanup.run();
    assertThat(remaining(cutoff)).containsExactly(cutoff.plusSeconds(1));
    cleanup.run();
    assertThat(remaining(cutoff)).containsExactly(cutoff.plusSeconds(1));
  }

  private List<LocalDateTime> remaining(LocalDateTime cutoff) {
    return jdbc.queryForList(
        "select expires_at from attest_challenges where expires_at between ? and ? order by expires_at",
        LocalDateTime.class,
        cutoff.minusSeconds(1000),
        cutoff.plusSeconds(1));
  }
}
