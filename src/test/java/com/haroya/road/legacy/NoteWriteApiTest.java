package com.haroya.road.legacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import com.haroya.road.device.api.ProfileReview;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.TestClock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class NoteWriteApiTest extends NoteApiFixture {
  @Test
  void deletionWinsAgainstWaitingReplyAndLike() throws Exception {
    long root = note(writer, null);
    long child = note(writer, root);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var attempts =
          transactions.execute(
              status -> {
                jdbc.update("DELETE FROM notes WHERE id = ?", root);
                var pendingReply = executor.submit(() -> reply(root, Map.of("body", "a")));
                var pendingLike = executor.submit(() -> react(reader, child, true));
                verify(query, timeout(10000)).lockRoot(root);
                verify(query, timeout(10000)).lockRoot(child);
                return List.of(pendingReply, pendingLike);
              });
      for (var attempt : attempts) rejected(attempt.get(15, TimeUnit.SECONDS), 404, "not_found");
    }
  }

  @Test
  void writeBudgetsIncludeAuthenticationAndLatestCounts() throws Exception {
    long root = note(writer, null);
    var created =
        contracts.capture("legacy-write-reply", () -> reply(root, Map.of("body", "再開"))).value();
    assertThat(created.getStatusCode().value()).isEqualTo(201);
    long child = created.getBody().path("id").asLong();
    for (int i = 0; i < 2; i++) {
      state(
          contracts.capture("legacy-write-like", () -> react(reader, child, true)).value(),
          child,
          1,
          true);
    }
    for (int i = 0; i < 2; i++) {
      state(
          contracts.capture("legacy-write-unlike", () -> react(reader, child, false)).value(),
          child,
          0,
          false);
    }
    state(
        contracts.capture("legacy-write-root-like", () -> react(reader, root, true)).value(),
        root,
        1,
        true);
    state(
        contracts.capture("legacy-write-root-unlike", () -> react(reader, root, false)).value(),
        root,
        0,
        false);
    rejected(
        contracts.capture("legacy-write-rejected", () -> reply(root, Map.of("body", " "))).value(),
        400,
        "body_length");
    report(root);
    rejected(
        contracts.capture("legacy-write-rejected", () -> reply(root, Map.of("body", "a"))).value(),
        404,
        "not_found");
    rejected(
        contracts
            .capture("legacy-write-missing", () -> react(reader, Long.MAX_VALUE, true))
            .value(),
        404,
        "not_found");
  }

  private ResponseEntity<JsonNode> reply(long root, Object request) {
    return client
        .post()
        .uri("/notes/{id}/replies", root)
        .headers(h -> h.setBearerAuth(reader.token()))
        .body(request)
        .retrieve()
        .toEntity(JsonNode.class);
  }

  private ResponseEntity<JsonNode> react(Member member, long id, boolean on) {
    return (on ? client.put() : client.delete())
        .uri("/notes/{id}/like", id)
        .headers(h -> h.setBearerAuth(member.token()))
        .retrieve()
        .toEntity(JsonNode.class);
  }

  private long likes(long id) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM note_likes WHERE note_id = ?", Long.class, id);
  }

  private static void rejected(ResponseEntity<JsonNode> response, int status, String code) {
    assertThat(response.getStatusCode().value()).isEqualTo(status);
    assertThat(response.getBody().path("error").asString()).isEqualTo(code);
  }

  private void state(ResponseEntity<JsonNode> response, long id, long likes, boolean liked) {
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(response.getBody())
        .isEqualTo(
            json.readTree(
                """
        {"id":%d,"likes":%d,"liked":%s}
        """
                    .formatted(id, likes, liked)));
  }

  @Test
  void returnsTheSameReplyAsTheThread(@Autowired TestClock clock) {
    long root = note(writer, null);
    clock.set(AT.plusNanos(123456789));
    var response =
        reply(root, Map.of("body", "  運転\n\n\n再開 ", "stationId", "s000002", "category", "chat"));
    assertThat(response.getStatusCode().value()).isEqualTo(201);
    var item = response.getBody();
    long id = item.path("id").asLong();
    assertThat(id).isGreaterThan(root);
    assertThat(item)
        .isEqualTo(
            json.readTree(
                """
        {"id":%d,"stationId":"s000001","parentId":%d,"category":"service","line":null,
        "body":"運転\\n\\n再開","nickname":"reader","author":"%s","createdAt":"%s",
        "likes":0,"liked":false,"mine":true,"replies":0}
        """
                    .formatted(id, root, reader.mark(), AT.plusNanos(123456000))));
    assertThat(page(get(reader, "/" + root + "/replies"), id).path("notes").get(0)).isEqualTo(item);
    assertThat(page(get(writer, ""), root).path("notes").get(0).path("replies").asInt()).isOne();
  }

  @Test
  void acceptsOneToTwoHundredGraphemesAndMasksHiddenNickname(@Autowired ProfileReview profiles) {
    long root = note(reader, null, null, "murmur", AT);
    transactions.executeWithoutResult(status -> profiles.setHidden(reader.mark(), true));
    for (String body : List.of("a", "👨‍👩‍👧‍👦".repeat(200))) {
      var response = reply(root, Map.of("body", body));
      assertThat(response.getStatusCode().value()).isEqualTo(201);
      var item = response.getBody();
      assertThat(item.path("nickname").asString()).isEqualTo("匿名");
      assertThat(item.path("body").asString()).isEqualTo(body);
      assertThat(item.path("stationId").isNull()).isTrue();
      assertThat(item.path("category").asString()).isEqualTo("murmur");
    }
  }

  @Test
  void rejectsMalformedEmptyAndOversizedReplies() {
    long root = note(writer, null);
    for (var request :
        List.of(
            Map.of(),
            Map.of("body", 1),
            Map.of("body", " \n "),
            Map.of("body", "a\u200bb"),
            Map.of("body", "🚃".repeat(201)))) {
      rejected(reply(root, request), 400, "body_length");
    }
    rejected(reply(root, Map.of("body", "死ね")), 400, "banned_words");
    page(get(reader, "/" + root + "/replies"));
  }

  @Test
  void requiresAuthenticationForEveryWrite() throws Exception {
    long root = note(writer, null);
    for (var request :
        List.of(
            client.post().uri("/notes/{id}/replies", root).body(Map.of("body", "a")),
            client.put().uri("/notes/{id}/like", root),
            client.delete().uri("/notes/{id}/like", root))) {
      rejected(
          contracts
              .capture("legacy-write-anonymous", () -> request.retrieve().toEntity(JsonNode.class))
              .value(),
          401,
          "unauthorized");
    }
  }

  @Test
  void noWritesToMissingBlockedReportedOrNestedNotes() throws Exception {
    var blocked = blocked();
    long hidden = note(blocked, null);
    long reported = note(writer, null);
    report(reported);
    long root = note(writer, null);
    long child = note(writer, root);
    long reportedChild = note(writer, root);
    long blockedChild = note(blocked, root);
    report(reportedChild);
    rejected(reply(child, Map.of("body", "a")), 404, "not_found");
    for (long id :
        List.of(
            Long.MAX_VALUE,
            hidden,
            reported,
            note(writer, hidden),
            note(reader, reported),
            blockedChild,
            reportedChild,
            note(writer, child))) {
      rejected(reply(id, Map.of("body", "a")), 404, "not_found");
      rejected(react(reader, id, true), 404, "not_found");
      rejected(react(reader, id, false), 404, "not_found");
      assertThat(likes(id)).isZero();
    }
    page(get(writer, "/" + root + "/replies"), child, reportedChild, blockedChild);
  }

  @Test
  void duplicateTapsRespectOtherDevicesAndReturnFreshState() {
    long root = note(writer, null);
    long child = note(reader, root);
    for (long id : List.of(root, child)) {
      state(react(reader, id, true), id, 1, true);
      state(react(writer, id, true), id, 2, true);
      state(react(reader, id, true), id, 2, true);
      state(react(reader, id, false), id, 1, false);
      state(react(reader, id, false), id, 1, false);
      state(react(writer, id, false), id, 0, false);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void parallelTapsSerializeCounts(boolean sameDevice) throws Exception {
    long id = note(writer, null);
    var barrier = new CyclicBarrier(2);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var calls =
          List.of(reader, sameDevice ? reader : writer).stream()
              .map(
                  member ->
                      executor.submit(
                          () -> {
                            barrier.await(10, TimeUnit.SECONDS);
                            return react(member, id, true);
                          }))
              .toList();
      var counts = new ArrayList<Long>();
      for (var call : calls) {
        var response = call.get(15, TimeUnit.SECONDS);
        long count = response.getBody().path("likes").asLong();
        state(response, id, count, true);
        counts.add(count);
      }
      assertThat(counts).containsExactlyInAnyOrder(1L, sameDevice ? 1L : 2L);
    }
  }

  @Test
  void latePutResponseCannotUndoNewerDelete() {
    long root = note(writer, null);
    var earlier =
        client
            .put()
            .uri("/notes/{id}/like", root)
            .headers(h -> h.setBearerAuth(reader.token()))
            .exchange(
                (request, response) -> {
                  state(react(reader, root, false), root, 0, false);
                  return ResponseEntity.status(response.getStatusCode())
                      .body(response.bodyTo(JsonNode.class));
                });
    state(earlier, root, 1, true);
    var item = page(get(reader, ""), root).path("notes").get(0);
    assertThat(item.path("liked").asBoolean()).isFalse();
    assertThat(item.path("likes").asLong()).isZero();
  }

  @Test
  void reportCommittedWhileWaitingProtectsTheChildLike() throws Exception {
    long root = note(writer, null);
    long child = note(writer, root);
    like(reader, child);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var attempt =
          transactions.execute(
              status -> {
                jdbc.queryForObject(
                    "SELECT id FROM notes WHERE id = ? FOR UPDATE", Long.class, root);
                var pending = executor.submit(() -> react(reader, child, false));
                verify(query, timeout(10000)).lockRoot(child);
                report(root);
                return pending;
              });
      rejected(attempt.get(15, TimeUnit.SECONDS), 404, "not_found");
    }
    assertThat(likes(child)).isOne();
  }

  @Test
  void failedAggregateRollsBackTheLike() {
    long root = note(writer, null);
    doThrow(new IllegalStateException()).when(query).likes(reader.id(), List.of(root));
    assertThat(react(reader, root, true).getStatusCode().is5xxServerError()).isTrue();
    assertThat(likes(root)).isZero();
  }
}
