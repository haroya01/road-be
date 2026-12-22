package com.haroya.road.legacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.legacy.api.NoteReview;
import com.haroya.road.moderation.api.CaseActions;
import com.haroya.road.moderation.api.CaseQuery;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.support.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class NoteModerationTest extends NoteApiFixture {
  @Autowired CaseQuery cases;

  @Test
  void onlyAuthorsCanDeleteAndRootDeletionRemovesTheEntireThread() throws Exception {
    long root = note(writer, null);
    long first = note(reader, root);
    long second = note(reader, root);
    like(reader, root);
    like(writer, first);
    like(writer, second);
    error(delete(reader, root), 403, "forbidden");
    error(delete(writer, first), 403, "forbidden");
    ok(delete(reader, first));
    page(get(null, "/" + root + "/replies"), second);
    ok(contracts.capture("legacy-moderation-delete", () -> delete(writer, root)).value());
    assertGone(root);
    error(delete(writer, root), 404, "not_found");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from note_likes where note_id in (?,?,?)",
                Long.class,
                root,
                first,
                second))
        .isZero();
  }

  @Test
  void rejectsAnonymousSelfInvalidBlockedAndMissingTargets() throws Exception {
    long root = note(writer, null);
    long child = note(writer, root);
    error(delete(null, root), 401, "unauthorized");
    error(report(null, root, "spam"), 401, "unauthorized");
    for (long id : List.of(root, child)) error(report(writer, id, "spam"), 400, "report_target");
    for (Object bad : List.of(1, "", "unknown"))
      error(report(reader, root, bad), 400, "report_reason");
    var blocked = blocked();
    long parent = note(blocked, null);
    for (long id :
        List.of(
            parent, note(writer, parent), note(blocked, root), note(writer, child), Long.MAX_VALUE))
      error(report(reader, id, "spam"), 404, "not_found");
    assertThat(pending(Kind.NOTE)).isEmpty();
  }

  @Test
  void onlyFourthDistinctReporterHidesReplyBeforePaginationAndCounts() throws Exception {
    long root = note(writer, null);
    long child = note(writer, root);
    long sibling = note(writer, root);
    String path = "/" + root + "/replies";
    transactions.executeWithoutResult(
        s -> reports.accept(reader.id(), Kind.CARD, Long.toString(child), "other", null));
    page(get(reader, path), child, sibling);
    ok(contracts.capture("legacy-moderation-report", () -> report(reader, child, "spam")).value());
    var first = pending(Kind.NOTE).getFirst();
    ok(
        contracts
            .capture("legacy-moderation-duplicate", () -> report(reader, child, "other"))
            .value());
    assertThat(pending(Kind.NOTE)).containsExactly(first);
    assertThat(first.reasons()).containsExactly(new CaseQuery.Reason("spam", 1));
    assertThat(page(get(reader, path), sibling).path("total").asInt()).isOne();
    ok(report(register("two"), child, "abuse"));
    ok(report(register("three"), child, "personal"));
    page(get(null, path), child, sibling);
    var fourth = register("four");
    ok(contracts.capture("legacy-moderation-fourth", () -> report(fourth, child, "other")).value());
    assertThat(pending(Kind.CARD).getFirst().pending()).isOne();
    var item = pending(Kind.NOTE).getFirst();
    assertThat(item.target()).isEqualTo(Long.toString(child));
    assertThat(item.pending()).isEqualTo(4);
    assertThat(item.hiddenBy()).isEqualTo(CaseQuery.HiddenBy.AUTO);
    assertThat(page(get(null, path + "?limit=1"), sibling).path("total").asInt()).isOne();
    assertThat(page(get(null, path + "?after=" + sibling)).path("total").asInt()).isOne();
    assertThat(page(get(null, ""), root).path("notes").get(0).path("replies").asInt()).isOne();
    error(likeAsWriter(child), 404, "not_found");
    ok(delete(writer, child));
    page(get(null, path), sibling);
  }

  @Test
  void simultaneousThirdAndFourthReportsCloseTheThreadButAllowDeletion() throws Exception {
    long older = note(writer, null);
    long root = note(writer, null);
    long child = note(writer, root);
    ok(contracts.capture("legacy-moderation-root", () -> report(reader, root, "spam")).value());
    ok(report(register("two"), root, "spam"));
    var third = register("three");
    var fourth = register("four");
    ok(race(() -> report(third, root, "other"), () -> report(fourth, root, "spam")));
    page(get(null, "?limit=1"), older);
    error(get(null, "/" + root + "/replies"), 404, "not_found");
    error(reply(root), 404, "not_found");
    error(likeAsWriter(child), 404, "not_found");
    error(report(register("five"), child, "spam"), 404, "not_found");
    ok(delete(writer, root));
    assertGone(root);
  }

  @Test
  void racingReplyAndDeletionCannotLeaveAnOrphan() throws Exception {
    long root = note(writer, null);
    var result = race(() -> delete(writer, root), () -> reply(root));
    assertThat(result.getStatusCode().value()).isIn(201, 404);
    assertGone(root);
  }

  @Test
  void deletionAndFourthReportSerialize() throws Exception {
    long root = note(writer, null);
    long child = note(writer, root);
    for (int i = 0; i < 3; i++) ok(report(register("user" + i), child, "spam"));
    var result = race(() -> delete(writer, root), () -> report(reader, child, "other"));
    int status = result.getStatusCode().value();
    assertThat(status).isIn(204, 404);
    assertThat(pending(Kind.NOTE).getFirst().pending()).isEqualTo(status == 204 ? 4 : 3);
    assertGone(root);
  }

  @Test
  void restoreStartsANewRoundWithoutUndoingPersonalExclusion(
      @Autowired NoteReview review, @Autowired CaseActions actions) throws Exception {
    long root = note(writer, null);
    long child = note(writer, root);
    for (var member : List.of(reader, register("two"), register("three"), register("four")))
      ok(report(member, child, "spam"));
    var item = pending(Kind.NOTE).getFirst();
    transactions.executeWithoutResult(
        s -> {
          var detail = new NoteReview.Detail("遅延", true, true);
          assertThat(review.inspect(child)).contains(detail);
          assertThat(review.lock(child)).contains(detail);
          actions.decide(item.number(), item.version(), CaseActions.Decision.RESTORE);
          review.setHidden(child, false);
        });
    ok(report(register("five"), child, "personal"));
    var next = pending(Kind.NOTE).getFirst();
    assertThat(next.total()).isEqualTo(5);
    assertThat(next.pending()).isOne();
    page(get(null, "/" + root + "/replies"), child);
    page(get(reader, "/" + root + "/replies"));
    ok(delete(writer, root));
    transactions.executeWithoutResult(
        s -> {
          assertThat(review.inspect(child)).isEmpty();
          assertThat(review.lock(child)).isEmpty();
        });
  }

  @Test
  void fourthReportRollsBackTogetherAndCommittedHideStopsWaitingReply(
      @Autowired NoteWrite write, @Autowired NoteReview review) throws Exception {
    long root = note(writer, null);
    for (int i = 0; i < 3; i++) ok(report(register("user" + i), root, "spam"));
    var reporter = new CurrentDevice(reader.id(), "reader", reader.mark());
    var reason = json.readTree("\"spam\"");
    transactions.executeWithoutResult(
        s -> {
          write.report(reporter, root, reason);
          assertThat(review.inspect(root)).contains(new NoteReview.Detail("遅延", false, true));
          s.setRollbackOnly();
        });
    assertThat(pending(Kind.NOTE).getFirst().pending()).isEqualTo(3);
    page(get(reader, ""), root);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var attempt =
          transactions.execute(
              s -> {
                write.report(reporter, root, reason);
                clearInvocations(query);
                var waiting = executor.submit(() -> reply(root));
                verify(query, timeout(10000)).lockRoot(root);
                return waiting;
              });
      error(attempt.get(15, TimeUnit.SECONDS), 404, "not_found");
    }
    assertThat(
            jdbc.queryForObject("select count(*) from notes where parent_id=?", Long.class, root))
        .isZero();
  }

  @Test
  void migrationBackfillsOnlyHiddenNotesAndIgnoresMatchingCardIds() throws Exception {
    long root = note(writer, null);
    long child = note(writer, root);
    long sibling = note(writer, root);
    for (var member : List.of(reader, register("two"), register("three"), register("four"))) {
      transactions.executeWithoutResult(
          s -> {
            reports.accept(member.id(), Kind.NOTE, Long.toString(child), "spam", null);
            reports.accept(member.id(), Kind.CARD, Long.toString(root), "spam", null);
          });
    }
    var scripts =
        new PathMatchingResourcePatternResolver()
            .getResources("classpath:db/migration/V*__legacy_moderation_hidden.sql");
    assertThat(scripts).hasSize(1);
    var sql =
        scripts[0].getContentAsString(StandardCharsets.UTF_8).replace("notes ", "prior_notes ");
    try (var connection = jdbc.getDataSource().getConnection();
        var statement = connection.createStatement()) {
      statement.execute("create temporary table prior_notes (id bigint primary key)");
      try {
        statement.execute(
            "insert into prior_notes values (%d),(%d),(%d)".formatted(root, child, sibling));
        ScriptUtils.executeSqlScript(
            connection, new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)));
        try (var rows =
            statement.executeQuery("select id from prior_notes where moderation_hidden")) {
          assertThat(rows.next()).isTrue();
          assertThat(rows.getLong(1)).isEqualTo(child);
          assertThat(rows.next()).isFalse();
        }
      } finally {
        statement.execute("drop temporary table prior_notes");
      }
    }
  }

  private void assertGone(long root) {
    assertThat(
            jdbc.queryForObject(
                "select count(*) from notes where id=? or parent_id=?", Long.class, root, root))
        .isZero();
  }

  private List<CaseQuery.Summary> pending(Kind kind) {
    return transactions.execute(s -> cases.page(CaseQuery.Queue.PENDING, kind, null).items());
  }

  private ResponseEntity<JsonNode> race(
      Callable<ResponseEntity<JsonNode>> first, Callable<ResponseEntity<JsonNode>> second)
      throws Exception {
    var start = new CyclicBarrier(2);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var pending =
          executor.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return first.call();
              });
      start.await(10, TimeUnit.SECONDS);
      var result = second.call();
      ok(pending.get(15, TimeUnit.SECONDS));
      return result;
    }
  }

  private ResponseEntity<JsonNode> delete(Member member, long id) {
    var request = client.delete().uri("/notes/{id}", id);
    if (member != null) request.headers(h -> h.setBearerAuth(member.token()));
    return request.retrieve().toEntity(JsonNode.class);
  }

  private ResponseEntity<JsonNode> report(Member member, long id, Object reason) {
    var request = client.post().uri("/notes/{id}/reports", id);
    if (member != null) request.headers(h -> h.setBearerAuth(member.token()));
    return request.body(Map.of("reason", reason)).retrieve().toEntity(JsonNode.class);
  }

  private ResponseEntity<JsonNode> reply(long root) {
    return client
        .post()
        .uri("/notes/{id}/replies", root)
        .headers(h -> h.setBearerAuth(writer.token()))
        .body(Map.of("body", "a"))
        .retrieve()
        .toEntity(JsonNode.class);
  }

  private ResponseEntity<JsonNode> likeAsWriter(long id) {
    return client
        .put()
        .uri("/notes/{id}/like", id)
        .headers(h -> h.setBearerAuth(writer.token()))
        .retrieve()
        .toEntity(JsonNode.class);
  }

  private static void ok(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(204);
    assertThat(response.getBody()).isNull();
  }

  private static void error(ResponseEntity<JsonNode> response, int status, String code) {
    assertThat(response.getStatusCode().value()).isEqualTo(status);
    assertThat(response.getBody().path("error").asString()).isEqualTo(code);
  }
}
