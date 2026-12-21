package com.haroya.road.find;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.TestClock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
class ChallengeCleanupTest {
  @Autowired JdbcTemplate jdbc;

  @Test
  @Transactional
  void deletesOneBoundedBatchOldestFirstIncludingTheExpiryBoundary(
      @Autowired TestClock clock, @Autowired ScheduledTaskHolder tasks) {
    var jobs =
        tasks.getScheduledTasks().stream()
            .map(task -> task.getTask().getRunnable())
            .filter(job -> job.toString().startsWith(ChallengeCleanup.class.getName() + "."))
            .toList();
    assertThat(jobs).hasSize(1);
    var cleanup = jobs.getFirst();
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
