package com.haroya.road.community;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.api.ReportQuery;
import com.haroya.road.support.IntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class CommunityModerationTest extends CommunityApiFixture {
  @Autowired ReportQuery queries;

  @Test
  void moderationRequiresRegistration() throws Exception {
    rejected(
        contracts.capture("community-moderation-anonymous", () -> delete(null, 1)).value(),
        401,
        "unauthorized");
    rejected(block(null, 1), 401, "unauthorized");
    rejected(report(null, 1, "spam"), 401, "unauthorized");
  }

  @Test
  void rejectsSelfModerationAndBadReasons() throws Exception {
    long id = publish(author, null);
    rejected(
        contracts.capture("community-moderation-self", () -> report(author, id, "spam")).value(),
        400,
        "report_target");
    rejected(block(author, id), 400, "block_target");
    for (var reason : List.of("SPAM", "fake", " ")) {
      rejected(report(reader, id, reason), 400, "report_reason");
    }
    for (var body : List.of(Map.of(), Map.of("reason", 123), Map.of("reason", List.of("spam")))) {
      rejected(
          send(reader, client.post().uri("/api/community/{id}/reports", id).body(body)),
          400,
          "report_reason");
    }
    assertThat(reportCount(id)).isZero();
  }

  @Test
  void anonymousBlockSurvivesRetriesAndDoesNotRevealTheMark() throws Exception {
    long root = publish(author, null);
    noContent(contracts.capture("community-moderation-block", () -> block(reader, root)).value());
    noContent(
        contracts.capture("community-moderation-block-repeat", () -> block(reader, root)).value());
    clock.set(NOW.plusSeconds(5));
    long second = publish(author, null);
    noContent(block(reader, second));
    rejected(post(reader.token(), second, draft()), 404, "not_found");
    rejected(report(reader, root, "spam"), 404, "not_found");
    var page = send(reader, client.get().uri("/api/me/blocks"));
    assertThat(page.getStatusCode().value()).isEqualTo(200);
    assertThat(page.getBody().path("marks").size()).isZero();
    assertThat(page.getBody().toString()).doesNotContain(author.mark());
    long other = publish(reader, null);
    clock.set(NOW.plusSeconds(10));
    publish(author, other);
  }

  @Test
  void globalAndAnonymousBlocksRemainIndependent() {
    long root = publish(author, null);
    String path = "/api/people/{mark}/block";
    blockAuthor();
    noContent(block(reader, root));
    rejected(report(reader, root, "spam"), 404, "not_found");
    noContent(send(reader, client.delete().uri(path, author.mark())));
    rejected(post(reader.token(), root, draft()), 404, "not_found");
    assertThat(reportCount(root)).isZero();
  }

  @Test
  void rejectsExpiredTargetsAfterTheLastMicrosecond() {
    long id = publish(author, null);
    clock.set(END.minusNanos(1000));
    noContent(report(reader, id, "abuse"));
    clock.set(END);
    rejected(report(reader, id, "abuse"), 404, "not_found");
    rejected(block(reader, id), 404, "not_found");
    rejected(delete(author, id), 404, "not_found");
  }

  private long reportCount(long id) {
    return transactions.execute(
        status -> queries.count(ReportIntake.Kind.COMMUNITY, Long.toString(id)));
  }

  @Test
  void countsDistinctReportersAcrossTheThresholdForOneReply() throws Exception {
    long root = publish(reader, null);
    long id = publish(author, root);
    noContent(
        contracts.capture("community-moderation-report", () -> report(reader, id, "spam")).value());
    noContent(
        contracts
            .capture("community-moderation-report-repeat", () -> report(reader, id, "other"))
            .value());
    assertThat(reportCount(id)).isOne();
    assertThat(
            jdbc.queryForObject(
                "SELECT reason FROM reports WHERE reporter = UUID_TO_BIN(?) AND kind = 'community' AND target = ?",
                String.class,
                reader.id().toString(),
                Long.toString(id)))
        .isEqualTo("spam");
    noContent(report(register("two"), id, "personal"));
    noContent(report(register("three"), id, "other"));
    assertThat(reportCount(id)).isEqualTo(3);
    assertThat(hidden(id)).isFalse();
    var fourth = register("four");
    noContent(
        contracts
            .capture("community-moderation-fourth", () -> report(fourth, id, "abuse"))
            .value());
    assertThat(hidden(id)).isTrue();
    noContent(report(fourth, id, "other"));
    assertThat(hidden(root)).isFalse();
    assertThat(reportCount(id)).isEqualTo(4);
    assertThat(reportCount(root)).isZero();
    assertThat(posts.existsById(id)).isTrue();
  }

  private boolean hidden(long id) {
    return jdbc.queryForObject(
        "select moderation_hidden from community_posts where id=?", Boolean.class, id);
  }

  @Test
  void hiddenParentsAndServicesRejectInteractionsButAllowOwnerDeletion() throws Exception {
    long root = publish(author, null);
    long child = publish(reader, root);
    clock.set(NOW.plusSeconds(5));
    long service = reportId();
    for (var member : List.of(reader, register("two"), register("three"), register("four"))) {
      noContent(report(member, root, "spam"));
      noContent(report(member, service, "spam"));
    }
    var visitor = register("visitor");
    rejected(post(visitor.token(), root, draft()), 404, "not_found");
    rejected(report(visitor, child, "spam"), 404, "not_found");
    rejected(agree(visitor, service + "/agreement", true), 404, "not_found");
    noContent(delete(author, root));
    noContent(delete(author, service));
  }

  @Test
  void simultaneousReportsCountOnce() throws Exception {
    long id = publish(author, null);
    together(() -> report(reader, id, "spam"), () -> report(reader, id, "abuse"));
    assertThat(reportCount(id)).isOne();
  }

  @Test
  void simultaneousBlocksOfTheSameAuthorAcrossPostsAreIdempotent() throws Exception {
    long first = publish(author, null);
    clock.set(NOW.plusSeconds(5));
    long second = publish(author, null);
    var inserting = new CyclicBarrier(2);
    doAnswer(
            call -> {
              inserting.await(10, TimeUnit.SECONDS);
              return call.callRealMethod();
            })
        .when(anonymousBlocks)
        .insert(any());
    together(() -> block(reader, first), () -> block(reader, second));
    rejected(post(reader.token(), first, draft()), 404, "not_found");
    rejected(post(reader.token(), second, draft()), 404, "not_found");
  }

  private void together(
      Callable<ResponseEntity<JsonNode>> first, Callable<ResponseEntity<JsonNode>> second)
      throws Exception {
    var barrier = new CyclicBarrier(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var attempts =
          List.of(first, second).stream()
              .map(
                  action ->
                      executor.submit(
                          () -> {
                            barrier.await(10, TimeUnit.SECONDS);
                            return action.call();
                          }))
              .toList();
      for (var attempt : attempts) noContent(attempt.get(15, TimeUnit.SECONDS));
    }
  }
}
