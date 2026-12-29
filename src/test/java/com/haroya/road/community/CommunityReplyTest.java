package com.haroya.road.community;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.support.IntegrationTest;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@IntegrationTest
class CommunityReplyTest extends CommunityApiFixture {
  @Test
  void inheritsLineAndExpiryUntilTheLastMicrosecond() throws Exception {
    long root = created(post(author.token(), null, draft())).path("id").asLong();
    clock.set(END.minusNanos(1000));
    var reply =
        created(
            contracts
                .capture("community-post-reply", () -> post(reader.token(), root, draft()))
                .value());
    assertThat(reply.path("parentId").asLong()).isEqualTo(root);
    assertThat(reply.path("line").asString()).isEqualTo(LINE);
    assertThat(reply.path("expiresAt").asString()).isEqualTo(END.toString());
    assertThat(reply.path("mine").asBoolean()).isTrue();
    assertThat(reply.path("originalPoster").asBoolean()).isFalse();
    clock.set(END);
    rejected(
        contracts
            .capture("community-post-expired", () -> post(reader.token(), root, draft()))
            .value(),
        404,
        "not_found");
    created(post(reader.token(), null, draft()));
  }

  @Test
  void expiresWhileWaitingForTheParentLock(@Autowired TransactionTemplate tx) throws Exception {
    long root = created(post(author.token(), null, draft())).path("id").asLong();
    clock.set(END.minusNanos(1000));
    try (var executor = Executors.newSingleThreadExecutor()) {
      var reply =
          tx.execute(
              status -> {
                jdbc.queryForObject(
                    "SELECT id FROM community_posts WHERE id = ? FOR UPDATE", Long.class, root);
                var future = executor.submit(() -> post(reader.token(), root, draft()));
                verify(posts, timeout(10000)).lock(root);
                clock.set(END);
                return future;
              });
      rejected(reply.get(15, TimeUnit.SECONDS), 404, "not_found");
    }
  }

  @Test
  void onlyMurmursOnTheSameLineCanReplyOnceDeep() {
    long root = created(post(author.token(), null, draft())).path("id").asLong();
    var otherLine = draft().put("line", "abcdef");
    otherLine.withObjectProperty("access").put("line", "abcdef");
    rejected(post(reader.token(), root, otherLine), 400, "thread");
    rejected(post(reader.token(), root, service()), 400, "thread");
    rejected(post(reader.token(), root, draft().put("body", "新宿駅")), 400, "location");
    long reply = created(post(reader.token(), root, draft())).path("id").asLong();
    clock.set(NOW.plusSeconds(5));
    rejected(post(author.token(), reply, draft()), 400, "thread");
    long report = created(post(author.token(), null, service())).path("id").asLong();
    rejected(post(reader.token(), report, draft()), 400, "thread");
    rejected(post(reader.token(), Long.MAX_VALUE, draft()), 404, "not_found");
  }

  @Test
  void hidesBlockedAuthors() throws Exception {
    long root = created(post(author.token(), null, draft())).path("id").asLong();
    noContent(block(reader, root));
    rejected(
        contracts
            .capture("community-post-blocked", () -> post(reader.token(), root, draft()))
            .value(),
        404,
        "not_found");
  }

  @Test
  void hidesReportsOnlyFromReporter(
      @Autowired TransactionTemplate tx, @Autowired ReportIntake reports) throws Exception {
    long root = created(post(author.token(), null, draft())).path("id").asLong();
    tx.executeWithoutResult(
        status ->
            reports.accept(
                reader.id(), ReportIntake.Kind.COMMUNITY, Long.toString(root), "spam", null));
    rejected(
        contracts
            .capture("community-post-reported", () -> post(reader.token(), root, draft()))
            .value(),
        404,
        "not_found");
    clock.set(NOW.plusSeconds(5));
    created(post(author.token(), root, draft()));
  }

  @Test
  void onlyAuthorDeletesAndParentDeletionCascades() throws Exception {
    long root = publish(author, null);
    long reply = publish(reader, root);
    rejected(
        contracts.capture("community-moderation-forbidden", () -> delete(reader, root)).value(),
        403,
        "forbidden");
    rejected(delete(author, reply), 403, "forbidden");
    noContent(contracts.capture("community-moderation-delete", () -> delete(author, root)).value());
    assertThat(posts.existsById(root)).isFalse();
    assertThat(posts.existsById(reply)).isFalse();
    rejected(delete(author, root), 404, "not_found");
    rejected(report(author, reply, "spam"), 404, "not_found");
    rejected(block(reader, root), 404, "not_found");
    rejected(post(reader.token(), root, draft()), 404, "not_found");
  }

  @Test
  void replyAuthorCanDeleteOnlyTheirReply() {
    long root = publish(author, null);
    long reply = publish(reader, root);
    noContent(delete(reader, reply));
    assertThat(posts.existsById(root)).isTrue();
    assertThat(posts.existsById(reply)).isFalse();
  }

  @Test
  void cannotReplyAfterParentDeletionWinsTheLock(@Autowired CommunityModeration moderation)
      throws Exception {
    long root = publish(author, null);
    try (var executor = Executors.newSingleThreadExecutor()) {
      var reply =
          transactions.execute(
              status -> {
                moderation.delete(new CurrentDevice(author.id(), "writer", author.mark()), root);
                var result = executor.submit(() -> post(reader.token(), root, draft()));
                verify(posts, timeout(10000).times(2)).lock(root);
                return result;
              });
      rejected(reply.get(15, TimeUnit.SECONDS), 404, "not_found");
    }
  }
}
