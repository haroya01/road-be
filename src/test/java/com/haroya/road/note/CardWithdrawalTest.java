package com.haroya.road.note;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.support.IntegrationTest;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class CardWithdrawalTest extends CardScheduleFixture {
  @Test
  void replacementDeviceCannotMatchOrWithdrawTheOriginalEvenWithTheSameRequestId()
      throws Exception {
    var original = created(post(token, 0));
    String replacement = register();
    assertThat(receipts(contracts.capture("note-mine-empty", () -> mine(replacement)).value()))
        .isEmpty();
    var copy = created(post(replacement, 0));
    assertThat(copy.get("id")).isNotEqualTo(original.get("id"));
    assertThat(receipts(mine(replacement))).containsExactly(copy);
    long id = original.get("id").asLong();
    notFound(contracts.capture("note-withdraw-other", () -> withdraw(replacement, id)).value());
    assertThat(receipts(mine(token))).containsExactly(original);
    assertThat(images(id)).isEqualTo(2);
  }

  @Test
  void withdrawsPublishedCardWithAllImagesAndLikesOnlyOnce() throws Exception {
    meta.put("showPhotos", true).put("backPhotoCount", 2);
    var receipt = created(post(token, 2));
    long id = receipt.get("id").asLong();
    clock.set(Instant.parse(receipt.get("publishAt").asString()));
    register();
    jdbc.update(
        "INSERT INTO card_likes (card_id, device_id) VALUES (?, UUID_TO_BIN(?))",
        id,
        authors.getLast());
    assertThat(images(id)).isEqualTo(4);
    assertThat(s3.keys("cards/" + id + "/")).hasSize(4);
    var response = contracts.capture("note-withdraw-present", () -> withdraw(token, id)).value();
    assertThat(response.getStatusCode().value()).isEqualTo(204);
    assertThat(response.getBody()).isNull();
    assertThat(s3.keys("cards/" + id + "/")).isEmpty();
    assertThat(store.presign(id, "front", 0)).isEmpty();
    notFound(contracts.capture("note-withdraw-absent", () -> withdraw(token, id)).value());
    assertThat(receipts(mine(token))).isEmpty();
    assertThat(images(id)).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM card_likes WHERE card_id=?", Integer.class, id))
        .isZero();
  }

  @Test
  void rolledBackWithdrawalNeverDeletes(
      @Autowired CardSchedules schedules, @Autowired TransactionTemplate transaction)
      throws Exception {
    var receipt = created(post(token, 0));
    long id = receipt.get("id").asLong();
    transaction.executeWithoutResult(
        status -> {
          schedules.withdraw(UUID.fromString(authors.getFirst()), id);
          em.flush();
          assertThat(s3.keys("cards/" + id + "/")).hasSize(2);
          status.setRollbackOnly();
        });
    assertThat(s3.keys("cards/" + id + "/")).hasSize(2);
    assertThat(images(id)).isEqualTo(2);
  }

  @Test
  void cancellationHoldsTheCardLockAcrossThePublicationBoundary(
      @Autowired CardSchedules schedules, @Autowired TransactionTemplate transaction)
      throws Exception {
    var receipt = created(post(token, 0));
    long id = receipt.get("id").asLong();
    var publishAt = Instant.parse(receipt.get("publishAt").asString());
    var competing = new TransactionTemplate(transaction.getTransactionManager());
    competing.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    clock.set(publishAt.minusMillis(1));
    transaction.executeWithoutResult(
        status -> {
          schedules.withdraw(UUID.fromString(authors.getFirst()), id);
          clock.set(publishAt);
          assertThatThrownBy(
                  () ->
                      competing.executeWithoutResult(
                          other ->
                              jdbc.queryForList(
                                  "SELECT id FROM cards WHERE id=? AND publish_at<=? FOR UPDATE NOWAIT",
                                  id,
                                  LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))))
              .rootCause()
              .isInstanceOfSatisfying(
                  SQLException.class, e -> assertThat(e.getErrorCode()).isEqualTo(3572));
        });
    assertThat(receipts(mine(token))).isEmpty();
    assertThat(images(id)).isZero();
  }

  @Test
  void concurrentCancellationsJustBeforePublicationLeaveNothingToPublish() throws Exception {
    var receipt = created(post(token, 0));
    long id = receipt.get("id").asLong();
    var publishAt = Instant.parse(receipt.get("publishAt").asString());
    clock.set(publishAt.minusMillis(1));
    var start = new CyclicBarrier(2);
    Callable<Integer> cancel =
        () -> {
          start.await(10, TimeUnit.SECONDS);
          return withdraw(token, id).getStatusCode().value();
        };
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(cancel);
      var second = executor.submit(cancel);
      assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(204, 404);
    }
    clock.set(publishAt);
    assertThat(receipts(mine(token))).isEmpty();
    assertThat(cards()).isZero();
    assertThat(images(id)).isZero();
  }

  @Test
  void mineAndWithdrawalRequireAuthentication() throws Exception {
    var receipt = created(post(token, 0));
    long id = receipt.get("id").asLong();
    rejected(contracts.capture("note-mine-anonymous", () -> mine("")).value(), 401);
    rejected(contracts.capture("note-withdraw-anonymous", () -> withdraw("", id)).value(), 401);
    assertThat(cards()).isOne();
  }

  private static void notFound(ResponseEntity<JsonNode> response) {
    rejected(response, 404);
    assertThat(response.getBody().path("error").asString()).isEqualTo("not_found");
  }
}
