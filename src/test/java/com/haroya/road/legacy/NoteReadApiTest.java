package com.haroya.road.legacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.ProfileReview;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.fixture.ReportFixture;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class NoteReadApiTest {
  private static final Instant AT = Instant.parse("2026-12-22T01:02:03Z");
  @Autowired JdbcTemplate jdbc;
  @Autowired JsonMapper json;
  @Autowired QueryContracts contracts;
  @Autowired TransactionTemplate transactions;
  @Autowired ReportIntake reports;
  @MockitoSpyBean DeviceDirectory directory;
  private RestClient client;
  private DeviceFixture devices;
  private final List<Member> members = new ArrayList<>();
  private Member reader;
  private Member writer;

  private record Member(UUID id, String mark, String token) {}

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api")
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    devices = new DeviceFixture(jdbc);
    reader = register("reader");
    writer = register("writer");
  }

  private Member register(String name) throws Exception {
    var issued =
        client
            .post()
            .uri("/devices")
            .body(Map.of("nickname", name))
            .retrieve()
            .body(JsonNode.class);
    String token = issued.path("token").asString();
    byte[] hash =
        MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    var member = new Member(devices.idFor(hash), issued.path("mark").asString(), token);
    members.add(member);
    return member;
  }

  @AfterEach
  void cleanup() {
    ReportFixture.cleanup(jdbc, reader.id());
    jdbc.update("DELETE FROM blocks WHERE blocker = UUID_TO_BIN(?)", reader.id().toString());
    for (Member member : members) {
      jdbc.update("DELETE FROM notes WHERE device_id = UUID_TO_BIN(?)", member.id().toString());
    }
    devices.close();
  }

  private long note(Member author, Long parent) {
    return note(author, parent, "s000001", "service", AT);
  }

  private long note(Member author, Long parent, String station, String category, Instant time) {
    return transactions.execute(
        status -> {
          jdbc.update(
              """
          INSERT INTO notes (device_id, parent_id, station_id, category, line_id, body, created_at)
          VALUES (UUID_TO_BIN(?), ?, ?, ?, '72d0b41dc2', '遅延', ?)
          """,
              author.id().toString(),
              parent,
              station,
              category,
              LocalDateTime.ofInstant(time, ZoneOffset.UTC));
          return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        });
  }

  private void like(Member member, long id) {
    jdbc.update(
        "INSERT INTO note_likes (note_id, device_id) VALUES (?, UUID_TO_BIN(?))",
        id,
        member.id().toString());
  }

  private void report(long id) {
    transactions.executeWithoutResult(
        status ->
            reports.accept(reader.id(), ReportIntake.Kind.NOTE, Long.toString(id), "spam", null));
  }

  private Member blocked() throws Exception {
    Member other = register("blocked");
    var result =
        client
            .put()
            .uri("/people/{mark}/block", other.mark())
            .headers(h -> h.setBearerAuth(reader.token()))
            .retrieve()
            .toBodilessEntity();
    assertThat(result.getStatusCode().value()).isEqualTo(204);
    return other;
  }

  private ResponseEntity<JsonNode> get(Member viewer, String suffix) {
    var request = client.get().uri("/notes" + suffix);
    if (viewer != null) request.headers(h -> h.setBearerAuth(viewer.token()));
    return request.retrieve().toEntity(JsonNode.class);
  }

  private static JsonNode page(ResponseEntity<JsonNode> response, Long... expected) {
    assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(200);
    var body = response.getBody();
    assertThat(body.path("notes").isArray()).isTrue();
    assertThat(body.path("notes")).extracting(n -> n.path("id").asLong()).containsExactly(expected);
    return body;
  }

  @Test
  void filtersBeforeLimitingAndCountsOnlyVisibleReplies() throws Exception {
    var blocked = blocked();
    long last = note(writer, null);
    long mine = note(reader, null, "s000002", "service", AT);
    long first = note(writer, null);
    report(note(writer, null));
    note(blocked, null);
    note(writer, null, "s000003", "service", AT);
    note(writer, null, "s000001", "chat", AT);
    note(writer, null, "s000001", "service", AT.minusNanos(1000));
    note(reader, first);
    note(blocked, first);
    report(note(writer, first));
    like(writer, first);
    like(reader, first);
    like(writer, mine);
    String query =
        "?category=service&stations=s000001,s000002&since=" + AT.getEpochSecond() + "&limit=2";
    var feed =
        page(contracts.capture("legacy-read-feed", () -> get(reader, query)).value(), first, mine);
    assertThat(feed.path("next").asLong()).isEqualTo(mine);
    assertThat(feed.path("total").isNull() || !feed.has("total")).isTrue();
    assertThat(feed.path("notes").get(0))
        .isEqualTo(
            json.readTree(
                """
        {"id":%d,"stationId":"s000001","parentId":null,"category":"service","line":"72d0b41dc2",
         "body":"遅延","nickname":"writer","author":"%s","createdAt":"%s",
         "likes":2,"liked":true,"mine":false,"replies":1}
        """
                    .formatted(first, writer.mark(), AT)));
    var second = feed.path("notes").get(1);
    assertThat(second.path("mine").booleanValue()).isTrue();
    assertThat(second.path("author").asString()).isEqualTo(reader.mark());
    assertThat(second.path("likes").asInt()).isEqualTo(1);
    assertThat(second.path("liked").booleanValue()).isFalse();
    assertThat(second.path("replies").asInt()).isZero();
    var tail = page(get(reader, query + "&before=" + mine), last);
    assertThat(tail.path("next").isNull()).isTrue();
  }

  @Test
  void repliesUseExclusiveAscendingCursorAndStableVisibleTotal() throws Exception {
    var blocked = blocked();
    long root = note(writer, null);
    long reported = note(writer, root);
    report(reported);
    long hidden = note(blocked, root);
    long first = note(reader, root);
    long second = note(writer, root);
    long third = note(reader, root);
    note(reader, note(writer, null));
    like(reader, second);
    String path = "/" + root + "/replies?limit=2";
    var feed =
        page(
            contracts.capture("legacy-read-replies", () -> get(reader, path)).value(),
            first,
            second);
    assertThat(feed.path("total").asInt()).isEqualTo(3);
    assertThat(feed.path("next").asLong()).isEqualTo(second);
    var reply = feed.path("notes").get(1);
    assertThat(reply.path("parentId").asLong()).isEqualTo(root);
    assertThat(reply.path("liked").booleanValue()).isTrue();
    assertThat(reply.path("replies").asInt()).isZero();
    var tail = page(get(reader, path + "&after=" + second), third);
    assertThat(tail.path("next").isNull()).isTrue();
    assertThat(tail.path("total").asInt()).isEqualTo(3);
    assertThat(page(get(reader, path + "&after=" + third)).path("total").asInt()).isEqualTo(3);
    assertThat(
            page(get(null, "/" + root + "/replies"), reported, hidden, first, second, third)
                .path("total")
                .asInt())
        .isEqualTo(5);
  }

  @Test
  void hiddenProfileMasksOnlyTheWritersNameOnPostsAndReplies(@Autowired ProfileReview profiles) {
    long root = note(writer, null);
    long reply = note(writer, root);
    long other = note(reader, root);
    transactions.executeWithoutResult(status -> profiles.setHidden(writer.mark(), true));

    var post = page(get(null, ""), root).path("notes").get(0);
    var replies = page(get(reader, "/" + root + "/replies"), reply, other).path("notes");
    for (var item : List.of(post, replies.get(0))) {
      assertThat(item.path("nickname").asString()).isEqualTo("匿名");
      assertThat(item.path("author").asString()).isEqualTo(writer.mark());
    }
    assertThat(replies.get(1).path("nickname").asString()).isEqualTo("reader");

    transactions.executeWithoutResult(status -> profiles.setHidden(writer.mark(), false));
    assertThat(page(get(reader, ""), root).path("notes").get(0).path("nickname").asString())
        .isEqualTo("writer");
  }

  @Test
  void missingBlockedReportedAndNonRootParentsAreIndistinguishable() throws Exception {
    long hidden = note(blocked(), null);
    long reported = note(writer, null);
    report(reported);
    long child = note(reader, reported);
    for (long id : List.of(hidden, reported, child, Long.MAX_VALUE)) {
      var response =
          contracts
              .capture("legacy-read-inaccessible", () -> get(reader, "/" + id + "/replies"))
              .value();
      assertThat(response.getStatusCode().value()).isEqualTo(404);
      assertThat(response.getBody().path("error").asString()).isEqualTo("not_found");
    }
    page(get(writer, "/" + reported + "/replies"), child);
  }

  @Test
  void emptyFeedAndEmptyThreadAreSuccessful() throws Exception {
    page(contracts.capture("legacy-read-empty", () -> get(reader, "")).value());
    long id = note(writer, null);
    var replies =
        page(
            contracts
                .capture("legacy-read-empty-thread", () -> get(reader, "/" + id + "/replies"))
                .value());
    assertThat(replies.path("total").asInt()).isZero();
    assertThat(replies.path("next").isNull()).isTrue();
  }

  @Test
  void directoryFailureDoesNotBecomeEmptySuccess() {
    long id = note(writer, null);
    note(reader, id);
    doThrow(new IllegalStateException()).when(directory).findAll(any());
    for (String path : List.of("", "/" + id + "/replies")) {
      assertThat(get(reader, path).getStatusCode().is5xxServerError()).isTrue();
    }
  }

  @Test
  void anonymousTimelineIncludesStationlessPostsAndClampsLimit() {
    long id = note(writer, null);
    for (int i = 0; i < 30; i++) note(reader, null, null, "murmur", AT);
    var feed = get(null, "?limit=31").getBody();
    assertThat(feed.path("notes")).hasSize(30);
    var first = feed.path("notes").get(0);
    assertThat(first.path("stationId").isNull()).isTrue();
    assertThat(first.path("mine").booleanValue()).isFalse();
    assertThat(first.path("liked").booleanValue()).isFalse();
    assertThat(get(null, "?limit=0").getBody().path("notes")).hasSize(1);
    page(get(null, "?before=" + feed.path("next").asLong()), id);
  }

  @Test
  void fullPagesUseTheSameQueryBudget() throws Exception {
    long root = note(writer, null);
    for (int i = 0; i < 30; i++) {
      Member member = i % 2 == 0 ? reader : writer;
      note(member, null);
      note(member, root);
    }
    var feed =
        contracts
            .capture("legacy-read-full-feed", () -> get(reader, "?category=service&since=0"))
            .value()
            .getBody();
    assertThat(feed.path("notes")).hasSize(30);
    assertThat(feed.path("next").asLong()).isPositive();
    var replies =
        contracts
            .capture("legacy-read-full-replies", () -> get(reader, "/" + root + "/replies"))
            .value()
            .getBody();
    assertThat(replies.path("notes")).hasSize(30);
    assertThat(replies.path("next").isNull()).isTrue();
    assertThat(replies.path("total").asInt()).isEqualTo(30);
  }

  @Test
  void pageAndCountsShareASnapshotDuringConcurrentReply() {
    long root = note(writer, null);
    var write = new TransactionTemplate(transactions.getTransactionManager());
    write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    doAnswer(
            invocation -> {
              write.executeWithoutResult(status -> note(reader, root));
              return invocation.callRealMethod();
            })
        .doCallRealMethod()
        .when(directory)
        .findAll(any());
    assertThat(page(get(reader, ""), root).path("notes").get(0).path("replies").asInt()).isZero();
    assertThat(page(get(reader, ""), root).path("notes").get(0).path("replies").asInt())
        .isEqualTo(1);
  }

  @Test
  void rejectsTooManyStations() {
    var response = get(null, "?stations=" + "s000001,".repeat(600) + "s000002");
    assertThat(response.getStatusCode().value()).isEqualTo(400);
    assertThat(response.getBody().path("error").asString()).isEqualTo("stations");
  }

  @ParameterizedTest
  @CsvSource({
    "?since=bad,type_mismatch",
    "?since=-1,since",
    "?since=9223372036854775807,since",
    "?category=unknown,category",
    "?stations=bad,station",
    "?before=bad,type_mismatch",
    "/1/replies?after=bad,type_mismatch"
  })
  void invalidFiltersAreNotEmptyResults(String path, String error) {
    var response = get(null, path);
    assertThat(response.getStatusCode().value()).isEqualTo(400);
    assertThat(response.getBody().path("error").asString()).isEqualTo(error);
  }
}
