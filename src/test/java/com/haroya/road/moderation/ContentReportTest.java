package com.haroya.road.moderation;

import static com.haroya.road.moderation.api.ReportIntake.Kind.COMMUNITY;
import static com.haroya.road.moderation.api.ReportIntake.Kind.NOTE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.device.api.ProfileReview;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.moderation.api.CaseQuery;
import com.haroya.road.moderation.api.CaseQuery.Queue;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.moderation.api.ReportQuery;
import com.haroya.road.moderation.fixture.ReportFixture;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

@IntegrationTest
class ContentReportTest {
  @Autowired JdbcTemplate jdbc;
  @Autowired QueryContracts contracts;
  @Autowired TransactionTemplate tx;
  @Autowired ReportIntake intake;
  @Autowired ProfileReview profiles;
  @Autowired ReportQuery reports;
  private DeviceFixture devices;
  private Viewer me;
  private Viewer other;

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    devices = new DeviceFixture(jdbc);
    var client = RestClient.create("http://localhost:" + port);
    me = register(client, "first");
    other = register(client, "second");
  }

  private Viewer register(RestClient client, String nickname) throws Exception {
    var issued = DeviceFixture.issue(jdbc, nickname);
    var token = issued.path("token").asString();
    var hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    return new Viewer(devices.idFor(hash), issued.path("mark").asString());
  }

  @AfterEach
  void cleanup() {
    ReportFixture.cleanup(jdbc, me.id());
    ReportFixture.cleanup(jdbc, other.id());
    devices.close();
  }

  @ParameterizedTest
  @CsvSource({"COMMUNITY, community", "NOTE, note"})
  void keepsFirstReasonOnRetry(Kind kind, String type) throws Exception {
    contracts.capture("moderation-report-intake", () -> submit(kind, "personal"));
    contracts.capture("moderation-report-intake-repeat", () -> submit(kind, "spam"));
    assertThat(
            jdbc.queryForObject(
                "SELECT reason FROM reports WHERE reporter = UUID_TO_BIN(?) AND kind = ? AND target = '42'",
                String.class,
                me.id().toString(),
                type))
        .isEqualTo("personal");
  }

  private Void submit(Kind kind, String reason) {
    return tx.execute(
        status -> {
          intake.accept(me.id(), kind, "42", reason, null);
          return null;
        });
  }

  @Test
  void requiresTheCallersTransaction() {
    assertThatThrownBy(() -> reports.reportedBy(me, COMMUNITY))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> reports.count(NOTE, "42"))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  @Test
  void emptyAndAnonymousViewers() throws Exception {
    assertThat(
            contracts
                .capture(
                    "moderation-report-guest",
                    () -> tx.execute(status -> reports.reportedBy(Viewer.anonymous(), COMMUNITY)))
                .value())
        .isEmpty();
    assertThat(
            contracts
                .capture(
                    "moderation-report-targets",
                    () -> tx.execute(status -> reports.reportedBy(me, COMMUNITY)))
                .value())
        .isEmpty();
    assertThat(
            contracts
                .capture(
                    "moderation-report-count",
                    () -> tx.execute(status -> reports.count(COMMUNITY, "42")))
                .value())
        .isZero();
  }

  @Test
  void separatesViewerKindAndTargetAndCountsEachReporterOnce() {
    tx.executeWithoutResult(
        status -> {
          intake.accept(me.id(), COMMUNITY, "42", "spam", null);
          intake.accept(me.id(), COMMUNITY, "42", "other", null);
          intake.accept(me.id(), NOTE, "42", "spam", null);
          intake.accept(other.id(), COMMUNITY, "42", "abuse", null);
          intake.accept(other.id(), COMMUNITY, "43", "other", null);
          assertThat(reports.reportedBy(me, COMMUNITY)).containsExactly("42");
          assertThat(reports.reportedBy(other, COMMUNITY)).containsExactlyInAnyOrder("42", "43");
          assertThat(reports.reportedBy(other, NOTE)).isEmpty();
          assertThat(reports.reported(me, COMMUNITY, "42")).isTrue();
          assertThat(reports.reported(me, COMMUNITY, "43")).isFalse();
          assertThat(reports.reported(other, NOTE, "42")).isFalse();
          assertThat(reports.reported(Viewer.anonymous(), COMMUNITY, "42")).isFalse();
          assertThat(reports.count(COMMUNITY, "42")).isEqualTo(2);
          assertThat(reports.count(COMMUNITY, "43")).isOne();
          assertThat(reports.count(NOTE, "42")).isOne();
          status.setRollbackOnly();
        });
    tx.executeWithoutResult(
        status -> {
          assertThat(reports.reportedBy(me, COMMUNITY)).isEmpty();
          assertThat(reports.count(COMMUNITY, "42")).isZero();
        });
  }

  @ParameterizedTest
  @EnumSource(
      value = Kind.class,
      names = {"COMMUNITY", "NOTE"})
  void stillReadsReportsAfterPostDeletion(Kind kind) {
    tx.executeWithoutResult(
        status -> {
          jdbc.execute("CREATE TEMPORARY TABLE test_posts (id BIGINT PRIMARY KEY)");
          try {
            jdbc.update("INSERT INTO test_posts (id) VALUES (?)", Long.MAX_VALUE);
            var target = jdbc.queryForObject("SELECT id FROM test_posts", String.class);
            intake.accept(me.id(), kind, target, "other", null);
            assertThat(jdbc.update("DELETE FROM test_posts WHERE id = ?", Long.MAX_VALUE)).isOne();
          } finally {
            jdbc.execute("DROP TEMPORARY TABLE test_posts");
          }
        });
    tx.executeWithoutResult(
        status -> {
          String target = Long.toString(Long.MAX_VALUE);
          assertThat(reports.reportedBy(me, kind)).containsExactly(target);
          assertThat(reports.count(kind, target)).isOne();
        });
  }

  @Test
  void pagesEqualTimesWithoutSkippingAndUsesTheQueueIndex(
      @Autowired CaseQuery cases, @Autowired TestClock clock) throws Exception {
    clock.set(Instant.parse("2026-02-01T12:00:00Z"));
    try {
      jdbc.update(
          """
      insert into moderation_cases(case_number,kind,target,total_count,pending_count,round_no,version,hidden_by)
      with recursive ids(n) as (select 1 union all select n+1 from ids where n<1000)
      select random_bytes(16),'card',concat('archived-',n),1,0,2,2,'NONE' from ids
      """);
      for (int i = 1; i <= 21; i++) {
        String id = "case-" + i;
        tx.executeWithoutResult(
            status -> {
              intake.accept(me.id(), Kind.CARD, id, "spam", "private");
              intake.accept(me.id(), NOTE, id, "other", null);
            });
      }
      var page =
          contracts.capture("moderation-case-page", () -> cases.page(Queue.PENDING, null, null));
      assertThat(page.value().items()).hasSize(20);
      assertThat(page.value().items().toString()).doesNotContain("private", me.id().toString());
      var plan = jdbc.queryForMap("EXPLAIN " + page.queries().getFirst().sql(), 21);
      assertThat(plan).containsEntry("key", "moderation_cases_pending");
      assertThat(String.valueOf(plan.get("Extra"))).doesNotContain("filesort");
      var first = cases.page(Queue.PENDING, Kind.CARD, null);
      var last = cases.page(Queue.PENDING, Kind.CARD, first.next());
      assertThat(first.items()).hasSize(20);
      assertThat(last.items()).hasSize(1).doesNotContainAnyElementsOf(first.items());
      assertThat(last.next()).isNull();
    } finally {
      jdbc.update("delete from moderation_cases where kind='card' and target like 'archived-%'");
    }
  }

  @Test
  void longListAndSingleTargetUseOneQueryEach() throws Exception {
    jdbc.update(
        """
        INSERT INTO reports (reporter, kind, target, created_at)
        WITH RECURSIVE ids(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM ids WHERE n < 1000)
        SELECT UUID_TO_BIN(?), 'note', n, UTC_TIMESTAMP() FROM ids
        """,
        me.id().toString());
    var targets =
        contracts.capture(
            "moderation-report-targets", () -> tx.execute(status -> reports.reportedBy(me, NOTE)));
    assertThat(targets.value())
        .containsExactlyInAnyOrderElementsOf(
            IntStream.rangeClosed(1, 1000).mapToObj(Integer::toString).toList());
    var count =
        contracts.capture(
            "moderation-report-count", () -> tx.execute(status -> reports.count(NOTE, "42")));
    assertThat(count.value()).isOne();
    var plan = jdbc.queryForMap("EXPLAIN " + count.queries().getFirst().sql(), "note", "42");
    assertThat(plan).containsEntry("key", "reports_kind_target_round").containsEntry("type", "ref");
    assertThat(plan.get("Extra").toString()).contains("Using index");
  }

  @Test
  void concurrentDuplicateRollsBackWithoutLosingAnotherReporter(@LocalServerPort int port)
      throws Exception {
    var mark = register(RestClient.create("http://localhost:" + port), "owner").mark();
    var start = new CyclicBarrier(3);
    try (var executor = Executors.newFixedThreadPool(3)) {
      var requests =
          List.of(me, me, other).stream()
              .map(viewer -> executor.submit(() -> submitTogether(viewer, start, mark)))
              .toList();
      int committed = 0;
      for (var request : requests) {
        if (request.get(20, TimeUnit.SECONDS)) committed++;
      }
      assertThat(committed).isEqualTo(2);
    }
    tx.executeWithoutResult(
        status -> {
          assertThat(reports.count(Kind.PROFILE, mark)).isEqualTo(2);
          assertThat(reports.reportedBy(me, Kind.PROFILE)).containsExactly(mark);
          assertThat(reports.reportedBy(other, Kind.PROFILE)).containsExactly(mark);
        });
  }

  private boolean submitTogether(Viewer viewer, CyclicBarrier start, String mark) {
    try {
      tx.executeWithoutResult(
          status -> {
            assertThat(reports.count(Kind.PROFILE, mark)).isZero();
            try {
              start.await(10, TimeUnit.SECONDS);
            } catch (Exception e) {
              throw new AssertionError(e);
            }
            profiles.lock(mark).orElseThrow();
            intake.accept(viewer.id(), Kind.PROFILE, mark, "spam", null);
          });
      return true;
    } catch (DataIntegrityViolationException e) {
      assertThat(e.getCause())
          .isInstanceOfSatisfying(
              ConstraintViolationException.class,
              cause -> assertThat(cause.getErrorCode()).isEqualTo(1062));
      return false;
    }
  }
}
