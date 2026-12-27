package com.haroya.road.note;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.PUT;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.moderation.api.CaseActions;
import com.haroya.road.moderation.api.CaseQuery;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.moderation.fixture.ReportFixture;
import com.haroya.road.note.api.CardReview;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class CardReactionTest {
  private static final Instant PUBLICATION = Instant.parse("2027-01-01T00:00:00Z");
  @Autowired JdbcTemplate jdbc;
  @Autowired TestClock clock;
  @Autowired QueryContracts contracts;
  @Autowired ReportIntake intake;
  @Autowired CaseQuery cases;
  @Autowired CaseActions actions;
  @Autowired CardReview review;
  @Autowired CardImageStore images;
  @Autowired CardReactions reactions;
  @Autowired TransactionTemplate transaction;
  private RestClient client;
  private DeviceFixture devices;
  private final List<UUID> ids = new ArrayList<>();
  private User author;
  private User reader;
  private long id;

  private record User(UUID id, String mark, String token) {}

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(PUBLICATION);
    devices = new DeviceFixture(jdbc);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api")
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    author = register();
    reader = register();
    jdbc.update(
        """
        insert into cards(author,request_hash,fingerprint,kind,set_label,message,show_photos,back_photo_count,publish_at)
        values(uuid_to_bin(?),random_bytes(32),random_bytes(32),'story','東京','駅',false,0,'2027-01-01 00:00:00')
        """,
        author.id().toString());
    id =
        jdbc.queryForObject(
            "select id from cards where author=uuid_to_bin(?)", Long.class, author.id().toString());
  }

  private User register() throws Exception {
    var issued = DeviceFixture.issue(jdbc, "card" + UUID.randomUUID().toString().substring(0, 7));
    String token = issued.get("token").asString();
    byte[] hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(UTF_8));
    devices.track(hash);
    UUID device = devices.idFor(hash);
    ids.add(device);
    return new User(device, issued.get("mark").asString(), token);
  }

  @AfterEach
  void cleanup() {
    jdbc.update("delete from cards where id=?", id);
    for (var device : ids) ReportFixture.cleanup(jdbc, device);
    devices.close();
  }

  @Test
  void likesArePerDeviceAndIdempotentAtPublication() throws Exception {
    ok(contracts.capture("note-reaction-like", () -> like(reader, PUT)).value());
    ok(contracts.capture("note-reaction-repeat", () -> like(reader, PUT)).value());
    assertThat(likes()).isOne();
    ok(like(register(), PUT));
    ok(contracts.capture("note-reaction-unlike", () -> like(reader, DELETE)).value());
    ok(like(reader, DELETE));
    assertThat(likes()).isOne();
  }

  @Test
  void rejectsSelfAndUnauthenticatedReactions() {
    error(like(author, PUT), 400, "invalid_card");
    error(like(author, DELETE), 400, "invalid_card");
    error(report(author, "spam"), 400, "report_target");
    for (var method : List.of(PUT, DELETE)) {
      assertThat(
              client
                  .method(method)
                  .uri("/cards/{id}/like", id)
                  .retrieve()
                  .toBodilessEntity()
                  .getStatusCode()
                  .value())
          .isEqualTo(401);
    }
    assertThat(
            client
                .post()
                .uri("/cards/{id}/report", id)
                .body(Map.of("reason", "spam"))
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(401);
    assertThat(likes()).isZero();
    assertThat(pending(Kind.CARD)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", "{\"reason\":42}", "{\"reason\":\"unknown\"}"})
  void rejectsInvalidReason(String body) {
    error(
        client
            .post()
            .uri("/cards/{id}/report", id)
            .headers(h -> h.setBearerAuth(reader.token()))
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
            .body(body)
            .retrieve()
            .toEntity(JsonNode.class),
        400,
        "report_reason");
    assertThat(pending(Kind.CARD)).isEmpty();
  }

  @Test
  void unavailableBeforePublicationAndAfterWithdrawal() {
    clock.set(PUBLICATION.minusMillis(1));
    transaction.executeWithoutResult(s -> assertThat(review.inspect(id)).isEmpty());
    unavailable(reader);
    clock.set(PUBLICATION);
    ok(like(reader, PUT));
    ok(withdraw());
    unavailable(reader);
    assertThat(likes()).isZero();
    assertThat(pending(Kind.CARD)).isEmpty();
  }

  @Test
  void blockedAuthorCannotReceiveReactions() {
    ok(block(PUT));
    try {
      unavailable(reader);
      assertThat(pending(Kind.CARD)).isEmpty();
    } finally {
      ok(block(DELETE));
    }
    ok(like(reader, PUT));
  }

  @Test
  void fourthDistinctCardReportHidesOnlyTheCardAndStillAllowsWithdrawal() throws Exception {
    transaction.executeWithoutResult(
        s -> intake.accept(reader.id(), Kind.NOTE, Long.toString(id), "abuse", null));
    ok(like(reader, PUT));
    ok(contracts.capture("note-reaction-report", () -> report(reader, "spam")).value());
    var first = pending(Kind.CARD).getFirst();
    ok(contracts.capture("note-reaction-duplicate", () -> report(reader, "other")).value());
    assertThat(pending(Kind.CARD)).containsExactly(first);
    assertThat(first.reasons()).containsExactly(new CaseQuery.Reason("spam", 1));
    error(like(reader, PUT), 404, "not_found");
    error(like(reader, DELETE), 404, "not_found");
    ok(report(register(), "abuse"));
    ok(report(register(), "personal"));
    assertThat(pending(Kind.CARD).getFirst().pending()).isEqualTo(3);
    assertThat(hidden()).isFalse();
    var fourth = register();
    ok(like(fourth, PUT));
    ok(contracts.capture("note-reaction-fourth", () -> report(fourth, "other")).value());
    assertThat(hidden()).isTrue();
    var item = pending(Kind.CARD).getFirst();
    assertThat(item.pending()).isEqualTo(4);
    assertThat(item.hiddenBy()).isEqualTo(CaseQuery.HiddenBy.AUTO);
    assertThat(pending(Kind.NOTE).getFirst().pending()).isOne();
    unavailable(register());
    ok(withdraw());
    assertThat(likes()).isZero();
  }

  @Test
  void concurrentDuplicateTogglesAndReportsSerialize() throws Exception {
    race(() -> like(reader, PUT), () -> like(reader, PUT), 204);
    assertThat(likes()).isOne();
    race(() -> like(reader, DELETE), () -> like(reader, PUT), 204);
    assertThat(likes()).isBetween(0, 1);
    race(() -> like(reader, DELETE), () -> like(reader, DELETE), 204);
    assertThat(likes()).isZero();
    race(() -> report(reader, "spam"), () -> report(reader, "abuse"), 204);
    assertThat(pending(Kind.CARD).getFirst().pending()).isOne();
  }

  @Test
  void simultaneousThirdAndFourthReportStopPhotoAccessAndKeepTheReceipt() throws Exception {
    var front = images.put(id, "front", 0, new byte[] {1, 2, 3});
    transaction.executeWithoutResult(s -> images.attach(List.of(front)));
    ok(report(register(), "spam"));
    ok(report(register(), "spam"));
    var receipt = mine();
    assertThat(receipt.get(0).get("status").asString()).isEqualTo("published");
    assertThat(images.presign(id, "front", 0)).isPresent();
    var other = register();
    race(() -> report(reader, "personal"), () -> report(other, "abuse"), 204);
    assertThat(pending(Kind.CARD).getFirst().pending()).isEqualTo(4);
    assertThat(images.presign(id, "front", 0)).isEmpty();
    assertThat(receipt.at("/0/hidden").toString()).isEqualTo("false");
    assertThat(mine().at("/0/hidden").toString()).isEqualTo("true");
    ok(withdraw());
  }

  private JsonNode mine() {
    return client
        .get()
        .uri("/cards/mine")
        .headers(h -> h.setBearerAuth(author.token()))
        .retrieve()
        .body(JsonNode.class);
  }

  @Test
  void withdrawalRacesWithFourthReport() throws Exception {
    ok(report(register(), "spam"));
    ok(report(register(), "spam"));
    ok(report(register(), "spam"));
    ok(like(reader, PUT));
    int status = race(this::withdraw, () -> report(reader, "spam"), 204, 404);
    assertThat(pending(Kind.CARD).getFirst().pending()).isEqualTo(status == 204 ? 4 : 3);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from case_evidence join moderation_cases using(case_number) where kind='card' and target=?",
                Integer.class,
                Long.toString(id)))
        .isOne();
    assertThat(likes()).isZero();
    unavailable(reader);
  }

  @Test
  void concurrentWithdrawalAndLikeLeaveNoRows() throws Exception {
    race(this::withdraw, () -> like(reader, PUT), 204, 404);
    assertThat(likes()).isZero();
    unavailable(reader);
  }

  @Test
  void rollbackAndRestoreKeepTheCardInSyncWithItsReportRound() throws Exception {
    for (int i = 0; i < 3; i++) ok(report(register(), "spam"));
    transaction.executeWithoutResult(
        status -> {
          reactions.report(new CurrentDevice(reader.id(), "reader", reader.mark()), id, "spam");
          assertThat(hidden()).isTrue();
          status.setRollbackOnly();
        });
    assertThat(hidden()).isFalse();
    assertThat(pending(Kind.CARD).getFirst().pending()).isEqualTo(3);
    ok(report(reader, "spam"));
    var item = pending(Kind.CARD).getFirst();
    transaction.executeWithoutResult(
        status -> {
          assertThat(review.inspect(id)).contains(new CardReview.Detail("東京", "駅", true, false, 0));
          assertThat(review.lock(id)).contains(true);
          actions.decide(item.number(), item.version(), CaseActions.Decision.RESTORE);
          review.setHidden(id, false);
        });
    ok(report(register(), "other"));
    assertThat(hidden()).isFalse();
    var next = pending(Kind.CARD).getFirst();
    assertThat(next.total()).isEqualTo(5);
    assertThat(next.pending()).isOne();
    ok(like(register(), PUT));
    error(like(reader, PUT), 404, "not_found");
    ok(withdraw());
    transaction.executeWithoutResult(
        s -> {
          assertThat(review.inspect(id)).isEmpty();
          assertThat(review.lock(id)).isEmpty();
        });
  }

  private int race(
      Callable<ResponseEntity<JsonNode>> first,
      Callable<ResponseEntity<JsonNode>> second,
      int... statuses)
      throws Exception {
    var start = new CyclicBarrier(2);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var other =
          pool.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return second.call();
              });
      start.await(10, TimeUnit.SECONDS);
      ok(first.call());
      int status = other.get(15, TimeUnit.SECONDS).getStatusCode().value();
      assertThat(statuses).contains(status);
      return status;
    }
  }

  private List<CaseQuery.Summary> pending(Kind kind) {
    return cases.page(CaseQuery.Queue.PENDING, kind, null).items().stream()
        .filter(c -> c.target().equals(Long.toString(id)))
        .toList();
  }

  private boolean hidden() {
    return jdbc.queryForObject("select moderation_hidden from cards where id=?", Boolean.class, id);
  }

  private int likes() {
    return jdbc.queryForObject(
        "select count(*) from card_likes where card_id=?", Integer.class, id);
  }

  private void unavailable(User user) {
    error(like(user, PUT), 404, "not_found");
    error(like(user, DELETE), 404, "not_found");
    error(report(user, "spam"), 404, "not_found");
  }

  private ResponseEntity<JsonNode> like(User user, HttpMethod method) {
    return client
        .method(method)
        .uri("/cards/{id}/like", id)
        .headers(h -> h.setBearerAuth(user.token()))
        .retrieve()
        .toEntity(JsonNode.class);
  }

  private ResponseEntity<JsonNode> report(User user, String reason) {
    return client
        .post()
        .uri("/cards/{id}/report", id)
        .headers(h -> h.setBearerAuth(user.token()))
        .body(Map.of("reason", reason))
        .retrieve()
        .toEntity(JsonNode.class);
  }

  private ResponseEntity<JsonNode> block(HttpMethod method) {
    return client
        .method(method)
        .uri("/people/{mark}/block", author.mark())
        .headers(h -> h.setBearerAuth(reader.token()))
        .retrieve()
        .toEntity(JsonNode.class);
  }

  private ResponseEntity<JsonNode> withdraw() {
    return client
        .delete()
        .uri("/cards/{id}", id)
        .headers(h -> h.setBearerAuth(author.token()))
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
