package com.haroya.road.community;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@IntegrationTest
class CommunityApiTest {
  private static final Instant NOW = Instant.parse("2026-12-22T01:02:03.123456Z");
  private static final Instant END = NOW.plusSeconds(86400);
  private static final String LINE = "72d0b41dc2";
  private static final String FAMILY = "👨‍👩‍👧‍👦";
  @MockitoSpyBean CommunityPostRepository posts;
  @Autowired TestClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired JsonMapper json;
  @Autowired QueryContracts contracts;
  private RestClient client;
  private DeviceFixture devices;
  private Member author;
  private Member reader;

  private record Member(String token, String mark, UUID id) {}

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(NOW);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    devices = new DeviceFixture(jdbc);
    author = register("writer");
    reader = register("reader");
  }

  private Member register(String name) throws Exception {
    var issued =
        client
            .post()
            .uri("/api/devices")
            .body(Map.of("nickname", name))
            .retrieve()
            .body(JsonNode.class);
    var token = issued.path("token").asString();
    var hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    return new Member(token, issued.path("mark").asString(), devices.idFor(hash));
  }

  @AfterEach
  void cleanup() {
    jdbc.update("DELETE FROM reports WHERE reporter = UUID_TO_BIN(?)", reader.id().toString());
    jdbc.update("DELETE FROM blocks WHERE blocker = UUID_TO_BIN(?)", reader.id().toString());
    jdbc.update(
        "DELETE FROM community_posts WHERE device_id IN (UUID_TO_BIN(?), UUID_TO_BIN(?))",
        author.id().toString(),
        reader.id().toString());
    devices.close();
  }

  private ObjectNode draft() {
    var draft =
        json.createObjectNode().put("line", LINE).put("kind", "murmur").put("body", "各駅停車で一駅");
    draft
        .putObject("access")
        .put("line", LINE)
        .put("event", "here")
        .put("at", clock.instant().toString());
    return draft;
  }

  private ObjectNode service() {
    return draft().put("kind", "service").put("status", "delay").put("body", "");
  }

  private ResponseEntity<JsonNode> post(String token, Long parent, ObjectNode draft) {
    var request =
        client.post().uri("/api/community" + (parent == null ? "" : "/" + parent + "/replies"));
    if (token != null) request.headers(h -> h.setBearerAuth(token));
    return request.body(draft).retrieve().toEntity(JsonNode.class);
  }

  private static JsonNode created(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(201);
    var item = response.getBody();
    assertThat(item.path("id").asLong()).isPositive();
    return item;
  }

  private static void rejected(ResponseEntity<JsonNode> response, int code, String reason) {
    assertThat(response.getStatusCode().value()).isEqualTo(code);
    assertThat(response.getBody().path("error").asString()).isEqualTo(reason);
  }

  @Test
  void returnsOnlyAnonymousItemFieldsAndStoresNormalizedText() throws Exception {
    var body = draft().put("body", "  ガ\n\n\n一駅  ").put("source", "official").put("parentId", 42);
    var item =
        created(
            contracts
                .capture("community-post-create", () -> post(author.token(), null, body))
                .value());
    assertThat(item)
        .isEqualTo(
            json.readTree(
                """
      {"id":%d,"parentId":null,"line":"72d0b41dc2","kind":"murmur","source":"user",
       "status":null,"body":"ガ\\n\\n一駅","createdAt":"%s","expiresAt":"%s",
       "agreements":0,"agreed":false,"replies":0,"mine":true,"originalPoster":false}
      """
                    .formatted(item.path("id").asLong(), NOW, END)));
    assertThat(
            jdbc.queryForObject(
                "SELECT body FROM community_posts WHERE id = ?",
                String.class,
                item.path("id").asLong()))
        .isEqualTo("ガ\n\n一駅");
  }

  @Test
  void requiresRegistrationOnBothPaths() throws Exception {
    for (Long parent : java.util.Arrays.asList(null, 42L)) {
      rejected(
          contracts.capture("community-post-anonymous", () -> post(null, parent, draft())).value(),
          401,
          "unauthorized");
      rejected(
          contracts
              .capture(
                  "community-post-unknown",
                  () -> post(UUID.randomUUID().toString(), parent, draft()))
              .value(),
          401,
          "unauthorized");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"delay", "stopped", "crowded", "resumed"})
  void allowsReportsWithoutText(String status) {
    var item = created(post(author.token(), null, service().put("status", status)));
    assertThat(item.path("status").asString()).isEqualTo(status);
    assertThat(item.path("kind").asString()).isEqualTo("service");
    assertThat(item.path("body").asString()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {80, 200})
  void countsExtendedGraphemes(int limit) {
    var draft = limit == 80 ? service() : draft();
    var full = FAMILY.repeat(limit);
    rejected(post(author.token(), null, draft.put("body", full + "a")), 400, "body_length");
    assertThat(created(post(author.token(), null, draft.put("body", full))).path("body").asString())
        .isEqualTo(full);
  }

  @Test
  void rejectsInvalidStatusBodyAndAccess() throws Exception {
    for (var bad :
        List.of(
            service().putNull("status"),
            service().put("status", "notice"),
            service().put("status", "normal"),
            draft().put("status", "delay"),
            draft().put("body", "  "),
            draft().put("body", "a\u200bb"))) {
      rejected(
          contracts
              .capture("community-post-invalid", () -> post(author.token(), null, bad))
              .value(),
          400,
          "body_length");
    }
    var mismatch = draft();
    mismatch.withObjectProperty("access").put("line", "abcdef");
    for (var bad :
        List.of(
            mismatch,
            draft().putNull("access"),
            draft().put("line", ""),
            draft().put("kind", "fake"),
            draft().putNull("body"))) {
      rejected(post(author.token(), null, bad), 403, "forbidden");
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"新宿駅で停車", "３５．１２３、１３９．４５６", "-1.25 +120.1", "Ｓ００３７００", "s000001", "カタカナ駅"})
  void rejectsLocations(String body) {
    rejected(post(author.token(), null, draft().put("body", body)), 400, "location");
  }

  @Test
  void acceptsTheFerryLineOnBothPaths() {
    var body = draft().put("line", "jr-miyajima");
    body.withObjectProperty("access").put("line", "jr-miyajima");
    long root = created(post(author.token(), null, body)).path("id").asLong();
    assertThat(created(post(reader.token(), root, body)).path("line").asString())
        .isEqualTo("jr-miyajima");
  }

  @Test
  void rejectsInvalidFieldTypesAndUnknownStatus() {
    for (var invalid :
        List.of(
            draft().put("status", 123),
            service().put("status", "fake"),
            draft().put("status", false))) {
      rejected(post(author.token(), null, invalid), 403, "forbidden");
    }
  }

  @Test
  void rejectsMissingAndMalformedAccessEvidence() {
    var invalid = draft();
    var access = invalid.withObjectProperty("access");
    access.put("event", "manual");
    rejected(post(author.token(), null, invalid), 403, "forbidden");
    access.put("event", "here").put("at", "yesterday");
    rejected(post(author.token(), null, invalid), 403, "forbidden");
    access.remove("at");
    rejected(post(author.token(), null, invalid), 403, "forbidden");
    rejected(post(author.token(), null, draft().put("body", 123)), 403, "forbidden");
  }

  @ParameterizedTest
  @CsvSource({"here,300", "riding,300", "alighted,86400"})
  void enforcesAccessWindow(String event, long seconds) {
    var draft = draft();
    var access = draft.withObjectProperty("access").put("event", event);
    for (var at : List.of(NOW.plusNanos(1000), NOW.minusSeconds(seconds))) {
      access.put("at", at.toString());
      rejected(post(author.token(), null, draft), 403, "forbidden");
    }
    access.put("at", NOW.minusSeconds(seconds).plusNanos(1000).toString());
    created(post(author.token(), null, draft));
  }

  @Test
  void sharesCooldownAcrossThreadsAndKinds() throws Exception {
    long root = created(post(author.token(), null, draft())).path("id").asLong();
    clock.set(NOW.plusSeconds(5).minusNanos(1000));
    rejected(
        contracts
            .capture("community-post-cooldown", () -> post(author.token(), null, service()))
            .value(),
        429,
        "cooldown");
    rejected(post(author.token(), root, draft()), 429, "cooldown");
    clock.set(NOW.plusSeconds(5));
    var reply = created(post(author.token(), root, draft()));
    assertThat(reply.path("originalPoster").asBoolean()).isTrue();
    rejected(post(author.token(), null, draft()), 429, "cooldown");
  }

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
    assertThat(
            client
                .put()
                .uri("/api/people/{mark}/block", author.mark())
                .headers(h -> h.setBearerAuth(reader.token()))
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(204);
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
  void simultaneousFirstPostsCommitOnlyOnce() throws Exception {
    var barrier = new CyclicBarrier(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var attempts =
          List.of(draft(), service()).stream()
              .map(
                  body ->
                      executor.submit(
                          () -> {
                            barrier.await(10, TimeUnit.SECONDS);
                            return post(author.token(), null, body);
                          }))
              .toList();
      var first = attempts.getFirst().get(15, TimeUnit.SECONDS);
      var last = attempts.getLast().get(15, TimeUnit.SECONDS);
      rejected(first.getStatusCode().value() == 201 ? last : first, 429, "cooldown");
      created(first.getStatusCode().value() == 201 ? first : last);
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM community_posts WHERE device_id = UUID_TO_BIN(?)",
                  Long.class,
                  author.id().toString()))
          .isOne();
    }
  }
}
