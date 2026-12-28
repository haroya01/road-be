package com.haroya.road.community;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.community.api.PostReview;
import com.haroya.road.moderation.api.CaseActions;
import com.haroya.road.moderation.api.CaseQuery;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.support.IntegrationTest;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@IntegrationTest
class CommunityReviewTest extends CommunityApiFixture {
  @Test
  void expiredPostsAreErasedAndReportedOnesMoveToEvidence(
      @Autowired ExpiredPosts expired, @Autowired JdbcTemplate jdbc) {
    long plain = publish(author, null);
    long reported = publish(reader, null);
    clock.set(NOW.plusSeconds(5));
    publish(reader, plain);
    noContent(report(author, reported, "spam"));
    String count =
        "select count(*) from community_posts where device_id in (uuid_to_bin(?),uuid_to_bin(?))";
    clock.set(END.plusSeconds(3599));
    expired.run();
    assertThat(
            jdbc.queryForObject(
                count, Integer.class, author.id().toString(), reader.id().toString()))
        .isEqualTo(3);
    clock.set(END.plusSeconds(3600));
    expired.run();
    assertThat(
            jdbc.queryForObject(
                count, Integer.class, author.id().toString(), reader.id().toString()))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from case_evidence e join moderation_cases c on c.case_number=e.case_number where c.kind='community' and c.target=? and e.body is not null",
                Integer.class,
                Long.toString(reported)))
        .isOne();
    created(post(author.token(), null, draft()));
  }

  @Test
  void feedRestoresOnlyTheReportedReplyWithoutForgettingPersonalReports(
      @Autowired PostReview review, @Autowired CaseQuery cases, @Autowired CaseActions actions)
      throws Exception {
    long root = publish(reader, null);
    long reply = publish(author, root);
    clock.set(NOW.plusSeconds(5));
    publish(reader, root);
    for (var member : List.of(reader, register("two"), register("three")))
      noContent(report(member, reply, "spam"));
    assertThat(page(null, "").at("/items/0/replies").asInt()).isEqualTo(2);
    noContent(report(register("four"), reply, "spam"));
    assertThat(page(null, "").at("/items/0/replies").asInt()).isOne();
    assertThat(page(null, "/" + root + "/replies").path("items").size()).isOne();
    var detail = review.inspect(reply).orElseThrow();
    assertThat(detail.reply()).isTrue();
    assertThat(detail.body()).isEqualTo("各駅停車で一駅");
    assertThat(detail.expiresAt()).isEqualTo(END);
    assertThat(detail.hidden()).isTrue();
    var item =
        cases.page(CaseQuery.Queue.HIDDEN, ReportIntake.Kind.COMMUNITY, null).items().stream()
            .filter(c -> c.target().equals(Long.toString(reply)))
            .findFirst()
            .orElseThrow();
    transactions.executeWithoutResult(
        tx -> {
          assertThat(review.lock(reply)).contains(detail);
          actions.lock(item.number()).orElseThrow();
          actions.decide(item.number(), item.version(), CaseActions.Decision.RESTORE);
          review.setHidden(reply, false);
        });
    assertThat(page(null, "").at("/items/0/replies").asInt()).isEqualTo(2);
    noContent(report(register("five"), reply, "spam"));
    assertThat(page(null, "/" + root + "/replies").path("items").size()).isEqualTo(2);
    assertThat(page(reader, "").at("/items/0/replies").asInt()).isOne();
    noContent(delete(author, reply));
    assertThat(review.inspect(reply)).isEmpty();
    transactions.executeWithoutResult(tx -> assertThat(review.lock(reply)).isEmpty());
  }

  @Test
  void feedChecksParentAgainAfterReviewAndRollsBackWithTheCaller(@Autowired PostReview review)
      throws Exception {
    long root = publish(author, null);
    long child = publish(reader, root);
    transactions.executeWithoutResult(
        tx -> {
          review.lock(root).orElseThrow();
          review.setHidden(root, true);
          tx.setRollbackOnly();
        });
    assertThat(page(null, "/" + root + "/replies").path("items").size()).isOne();
    transactions.executeWithoutResult(
        tx -> {
          review.lock(root).orElseThrow();
          review.setHidden(root, true);
        });
    assertThat(page(author, "").path("items").size()).isZero();
    rejected(
        contracts
            .capture("community-feed-hidden", () -> get(reader, "/" + root + "/replies"))
            .value(),
        404,
        "not_found");
    assertThat(review.inspect(child).orElseThrow().hidden()).isFalse();
    noContent(delete(author, root));
    assertThat(review.inspect(child)).isEmpty();
  }

  @Test
  void reviewLocksBothParentAndReplyUntilTheCallerCommits(@Autowired PostReview review) {
    long root = publish(author, null);
    long reply = publish(reader, root);
    assertThatThrownBy(() -> review.lock(reply))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> review.setHidden(reply, true))
        .isInstanceOf(IllegalTransactionStateException.class);
    var other = new TransactionTemplate(transactions.getTransactionManager());
    other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    String sql = "SELECT id FROM community_posts WHERE id = ? FOR UPDATE NOWAIT";
    transactions.executeWithoutResult(
        tx -> {
          assertThat(review.lock(reply)).isPresent();
          for (long id : List.of(root, reply)) {
            assertThatThrownBy(() -> other.execute(s -> jdbc.queryForObject(sql, Long.class, id)))
                .rootCause()
                .isInstanceOfSatisfying(
                    SQLException.class, e -> assertThat(e.getErrorCode()).isEqualTo(3572));
          }
        });
    for (long id : List.of(root, reply)) {
      Long unlocked = other.execute(s -> jdbc.queryForObject(sql, Long.class, id));
      assertThat(unlocked).isEqualTo(id);
    }
  }

  @Test
  void reviewLockSeesAChangeCommittedAfterInspection(@Autowired PostReview review) {
    long root = publish(author, null);
    var other = new TransactionTemplate(transactions.getTransactionManager());
    other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transactions.executeWithoutResult(
        tx -> {
          assertThat(review.inspect(root).orElseThrow().hidden()).isFalse();
          other.executeWithoutResult(
              second -> {
                review.lock(root).orElseThrow();
                review.setHidden(root, true);
              });
          assertThat(review.lock(root).orElseThrow().hidden()).isTrue();
          review.setHidden(root, false);
        });
    assertThat(review.inspect(root).orElseThrow().hidden()).isFalse();
  }
}
