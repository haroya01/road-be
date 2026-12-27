package com.haroya.road.moderation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.PUT;

import com.haroya.road.device.api.Viewer;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class BlockTest {
  private static final String LIST = "/api/me/blocks";
  private static final String BLOCK = "/api/people/{mark}/block";
  @MockitoSpyBean BlockRepository blocks;
  @Autowired JdbcTemplate jdbc;
  @Autowired QueryContracts contracts;
  @Autowired JsonMapper json;
  private RestClient client;
  private DeviceFixture devices;
  private Member me;
  private Member other;

  private record Member(String token, String mark, UUID id) {}

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    devices = new DeviceFixture(jdbc);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    me = register("viewer");
    other = register("author");
  }

  @AfterEach
  void cleanup() {
    jdbc.update(
        "DELETE FROM blocks WHERE blocker IN (UUID_TO_BIN(?), UUID_TO_BIN(?))",
        me.id().toString(),
        other.id().toString());
    devices.close();
  }

  @Test
  void repeatsKeepCreationTimeAndRemoveOnlyTheRequestedPair(@Autowired TestClock clock)
      throws Exception {
    clock.set(Instant.parse("2026-01-01T01:02:03.123456Z"));
    accepted(
        contracts.capture("moderation-block-put", () -> change(PUT, me, other.mark())).value());
    clock.set(Instant.parse("2026-02-01T00:00:00Z"));
    accepted(
        contracts.capture("moderation-block-repeat", () -> change(PUT, me, other.mark())).value());
    assertThat(created()).containsExactly(LocalDateTime.parse("2026-01-01T01:02:03.123456"));
    page("empty", other, "", List.of(), false);
    accepted(change(PUT, other, me.mark()));
    var third = register("third");
    accepted(change(PUT, me, third.mark()));
    for (String id : List.of("moderation-block-delete", "moderation-block-absent")) {
      accepted(contracts.capture(id, () -> change(DELETE, me, other.mark())).value());
    }
    assertThat(created()).isEmpty();
    page("list", other, "", List.of(me.mark()), false);
    page("list", me, "", List.of(third.mark()), false);
  }

  @Test
  void rejectsInvalidTargetsWithoutChangingExistingBlocks() throws Exception {
    accepted(change(PUT, me, other.mark()));
    for (var method : List.of(PUT, DELETE)) {
      for (String mark : List.of(me.mark(), "0000000000000000", other.mark() + " ")) {
        rejected(
            contracts
                .capture("moderation-block-invalid-target", () -> change(method, me, mark))
                .value(),
            400,
            "block_target");
      }
    }
    page("list", me, "", List.of(other.mark()), false);
  }

  @Test
  void requiresRegisteredBearerEvenWhenListIsEmpty() throws Exception {
    for (var method : List.of(PUT, DELETE, GET)) {
      String path = method == GET ? LIST : BLOCK;
      for (String invalid : List.of("", "broken")) {
        rejected(
            contracts
                .capture(
                    "moderation-block-anonymous",
                    () -> request(method, invalid, path, other.mark()))
                .value(),
            401,
            "unauthorized");
      }

      String unknown = UUID.randomUUID().toString();
      rejected(
          contracts
              .capture(
                  "moderation-block-unknown", () -> request(method, unknown, path, other.mark()))
              .value(),
          401,
          "unauthorized");
    }
    assertThat(created()).isEmpty();
  }

  @Test
  void continuesAfterRemovingTheCursorRowAndAnEarlierRow(@Autowired TestClock clock)
      throws Exception {
    var marks =
        List.of(
                other.mark(),
                register("two").mark(),
                register("three").mark(),
                register("four").mark())
            .stream()
            .sorted()
            .toList();
    var start = Instant.parse("2026-02-01T01:02:03.123451Z");
    for (int i = 0; i < marks.size(); i++) {
      clock.set(start.plusNanos(i * 1000L));
      accepted(change(PUT, me, marks.get(i)));
    }
    var cursor = page("list-pair", me, "?limit=2", marks.reversed().subList(0, 2), true);
    page("next-empty", other, "?cursor=" + cursor, List.of(), false);
    accepted(change(DELETE, me, marks.getLast()));
    accepted(change(DELETE, me, marks.get(2)));
    var next = page("next", me, "?limit=1&cursor=" + cursor, List.of(marks.get(1)), true);
    page("next", me, "?limit=1&cursor=" + next, List.of(marks.getFirst()), false);
    accepted(change(DELETE, me, marks.getFirst()));
    page("next-empty", me, "?cursor=" + next, List.of(), false);
  }

  @Test
  void authenticatesBeforeValidatingTheCursor() throws Exception {
    rejected(
        contracts
            .capture("moderation-block-anonymous", () -> request(GET, "", LIST + "?cursor=bad"))
            .value(),
        401,
        "unauthorized");
  }

  @Test
  void rejectsMalformedCursorAndOutOfRangeLimit() throws Exception {
    for (String query :
        List.of(
            "cursor=",
            "cursor=bad",
            "cursor=" + other.mark(),
            "cursor=" + "!".repeat(32),
            "cursor=" + "A".repeat(31) + "=",
            "cursor=" + "A".repeat(33),
            "cursor=" + "g".repeat(32),
            "cursor=" + "f".repeat(32),
            "limit=0",
            "limit=51",
            "limit=-1")) {
      rejected(
          contracts
              .capture(
                  "moderation-block-invalid-page",
                  () -> request(GET, me.token(), LIST + "?" + query))
              .value(),
          400,
          "block_page");
    }
  }

  @Test
  void listsOnlyOutgoingBlocksInTheCallersTransaction(
      @Autowired BlockList list, @Autowired TransactionTemplate tx) throws Exception {
    var viewer = new Viewer(me.id(), me.mark());
    var reverse = new Viewer(other.id(), other.mark());
    assertThatThrownBy(() -> list.hiddenBy(viewer))
        .isInstanceOf(IllegalTransactionStateException.class);
    accepted(change(PUT, me, other.mark()));
    var third = register("third");
    accepted(change(PUT, me, third.mark()));
    assertThat(
            contracts
                .capture(
                    "moderation-block-hidden", () -> tx.execute(status -> list.hiddenBy(viewer)))
                .value())
        .containsExactlyInAnyOrder(other.id(), third.id());
    assertThat(
            contracts
                .capture(
                    "moderation-block-guest",
                    () -> tx.execute(status -> list.hiddenBy(Viewer.anonymous())))
                .value())
        .isEmpty();
    tx.executeWithoutResult(
        status -> {
          assertThat(list.hiddenBy(reverse)).isEmpty();
          assertThat(list.hides(viewer, other.id())).isTrue();
          assertThat(list.hides(reverse, me.id())).isFalse();
          assertThat(list.hides(viewer, me.id())).isFalse();
          assertThat(list.hides(Viewer.anonymous(), other.id())).isFalse();
          blocks.unblock(me.id(), other.id());
          assertThat(list.hiddenBy(viewer)).containsExactly(third.id());
          assertThat(list.hides(viewer, other.id())).isFalse();
          status.setRollbackOnly();
        });
    assertThat(created()).hasSize(1);
  }

  @Test
  void pagesFiftyAndFiftyOneBlocksWithIdenticalTimestamps(@Autowired TestClock clock)
      throws Exception {
    clock.set(Instant.parse("2026-02-01T01:02:03.123456Z"));
    var authors = new ArrayList<Member>();
    for (int i = 0; i < 51; i++) authors.add(register("page" + i));
    authors.sort(Comparator.comparing((Member member) -> member.id().toString()).reversed());
    var marks = authors.stream().map(Member::mark).toList();
    for (String mark : marks.subList(0, 50)) accepted(change(PUT, me, mark));
    page("list-maximum", me, "?limit=50", marks.subList(0, 50), false);
    accepted(change(PUT, me, marks.getLast()));
    String cursor = page("list-maximum", me, "", marks.subList(0, 50), true);
    page("next", me, "?cursor=" + cursor, List.of(marks.getLast()), false);
    accepted(change(DELETE, me, marks.get(49)));
    page("next", me, "?cursor=" + cursor, List.of(marks.getLast()), false);
  }

  @Test
  void concurrentPutsCommitOneBlock() throws Exception {
    var beforeInsert = new CyclicBarrier(2);
    doAnswer(
            call -> {
              beforeInsert.await(10, TimeUnit.SECONDS);
              return call.callRealMethod();
            })
        .when(blocks)
        .insert(any());
    Callable<ResponseEntity<JsonNode>> put = () -> change(PUT, me, other.mark());
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(put);
      var second = executor.submit(put);
      accepted(first.get(20, TimeUnit.SECONDS));
      accepted(second.get(20, TimeUnit.SECONDS));
    }
    verify(blocks, times(2)).insert(any());
    assertThat(created()).hasSize(1);
  }

  private List<LocalDateTime> created() {
    return jdbc.queryForList(
        "SELECT created_at FROM blocks WHERE blocker=UUID_TO_BIN(?) AND blocked=UUID_TO_BIN(?)",
        LocalDateTime.class,
        me.id().toString(),
        other.id().toString());
  }

  private Member register(String name) throws Exception {
    var issued = DeviceFixture.issue(jdbc, name);
    String token = issued.path("token").asString();
    var hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    return new Member(token, issued.path("mark").asString(), devices.idFor(hash));
  }

  private ResponseEntity<JsonNode> change(HttpMethod method, Member member, String mark) {
    return request(method, member.token(), BLOCK, mark);
  }

  private ResponseEntity<JsonNode> request(
      HttpMethod method, String token, String path, Object... args) {
    var request = client.method(method).uri(path, args);
    if (!token.isEmpty()) request.headers(h -> h.setBearerAuth(token));
    return request.retrieve().toEntity(JsonNode.class);
  }

  private String page(
      String contract, Member viewer, String query, List<String> marks, boolean hasNext)
      throws Exception {
    String id = "moderation-block-" + contract;
    var response = contracts.capture(id, () -> request(GET, viewer.token(), LIST + query)).value();
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    var body = response.getBody();
    assertThat(body.propertyNames()).containsExactlyInAnyOrder("marks", "nextCursor", "people");
    assertThat(body.get("marks")).isEqualTo(json.valueToTree(marks));
    assertThat(body.path("people").size()).isEqualTo(marks.size());
    for (int i = 0; i < marks.size(); i++) {
      var person = body.path("people").get(i);
      assertThat(person.propertyNames()).containsExactlyInAnyOrder("mark", "nickname");
      assertThat(person.path("mark").asString()).isEqualTo(marks.get(i));
      if (marks.get(i).equals(other.mark()))
        assertThat(person.path("nickname").asString()).isEqualTo("author");
    }
    var cursor = body.get("nextCursor");
    if (!hasNext) {
      assertThat(cursor.isNull()).isTrue();
      return null;
    }
    assertThat(cursor.isString()).isTrue();
    assertThat(cursor.asString()).matches("[A-Za-z0-9_-]+").isNotIn(marks);
    return cursor.asString();
  }

  private static void accepted(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(204);
    assertThat(response.getBody()).isNull();
  }

  private static void rejected(ResponseEntity<JsonNode> response, int code, String error) {
    assertThat(response.getStatusCode().value()).isEqualTo(code);
    assertThat(response.getBody().path("error").asString()).isEqualTo(error);
  }
}
