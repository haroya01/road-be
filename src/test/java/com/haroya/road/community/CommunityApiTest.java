package com.haroya.road.community;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import com.haroya.road.community.api.PostReview;
import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.moderation.api.CaseActions;
import com.haroya.road.moderation.api.CaseQuery;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.api.ReportQuery;
import com.haroya.road.moderation.fixture.ReportFixture;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@IntegrationTest
class CommunityApiTest {
  private static final Instant NOW = Instant.parse("2026-12-22T01:02:03.123456Z");
  private static final Instant ISSUED = Instant.parse("2026-12-22T01:02:03.123Z");
  private static final Instant END = NOW.plusSeconds(86400);
  private static final String LINE = "72d0b41dc2";
  private static final String FAMILY = "👨‍👩‍👧‍👦";
  @MockitoSpyBean CommunityPostRepository posts;
  @MockitoSpyBean CommunityBlockRepository anonymousBlocks;
  @Autowired ReportQuery queries;
  @Autowired TransactionTemplate transactions;
  @Autowired TestClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired JsonMapper json;
  @Autowired QueryContracts contracts;
  private RestClient client;
  private DeviceFixture devices;
  private final List<UUID> members = new ArrayList<>();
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
    var issued = DeviceFixture.issue(jdbc, name);
    var token = issued.path("token").asString();
    var hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    var id = devices.idFor(hash);
    members.add(id);
    return new Member(token, issued.path("mark").asString(), id);
  }

  @AfterEach
  void cleanup() {
    for (var id : members) {
      ReportFixture.cleanup(jdbc, id);
    }
    jdbc.update(
        "DELETE FROM community_blocks WHERE blocker = UUID_TO_BIN(?)", reader.id().toString());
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
  void rejectsBannedWordsInPostsReportsAndReplies() {
    rejected(post(author.token(), null, draft().put("body", "死ね")), 400, "banned_words");
    rejected(post(author.token(), null, service().put("body", "死ね")), 400, "banned_words");
    long root = created(post(author.token(), null, draft())).path("id").asLong();
    rejected(post(reader.token(), root, draft().put("body", "死ね")), 400, "banned_words");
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
    for (var at : List.of(NOW.plusSeconds(60).plusNanos(1), NOW.minusSeconds(seconds))) {
      access.put("at", at.toString());
      rejected(post(author.token(), null, draft), 403, "forbidden");
    }
    access.put("at", NOW.plusSeconds(60).toString());
    CommunityDraft.from(draft, NOW);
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
    noContent(block(reader, root));
    rejected(
        contracts
            .capture("community-post-blocked", () -> post(reader.token(), root, draft()))
            .value(),
        404,
        "not_found");
  }

  private void blockAuthor() {
    noContent(send(reader, client.put().uri("/api/people/{mark}/block", author.mark())));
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

  private String official(String line, Instant issued) {
    return "official/agreement?line=" + line + "&issuedAt=" + issued;
  }

  private long reportId() {
    return created(post(author.token(), null, service())).path("id").asLong();
  }

  private ResponseEntity<JsonNode> put(Member member, String path) {
    return send(member, client.put().uri("/api/community/" + path));
  }

  private long publish(Member writer, Long parent) {
    return created(post(writer.token(), parent, draft())).path("id").asLong();
  }

  private ResponseEntity<JsonNode> delete(Member member, long id) {
    return send(member, client.delete().uri("/api/community/{id}", id));
  }

  private ResponseEntity<JsonNode> block(Member member, long id) {
    return send(member, client.put().uri("/api/community/{id}/block", id));
  }

  private ResponseEntity<JsonNode> report(Member member, long id, String reason) {
    return send(
        member,
        client.post().uri("/api/community/{id}/reports", id).body(Map.of("reason", reason)));
  }

  private ResponseEntity<JsonNode> send(Member member, RestClient.RequestHeadersSpec<?> request) {
    if (member != null) request.headers(h -> h.setBearerAuth(member.token()));
    return request.retrieve().toEntity(JsonNode.class);
  }

  private ResponseEntity<JsonNode> agree(Member member, String path, boolean on) {
    return put(member, path + (path.contains("?") ? "&" : "?") + "on=" + on);
  }

  private ResponseEntity<JsonNode> measured(String scenario, String path, boolean on)
      throws Exception {
    return contracts
        .capture("community-agreement-" + scenario, () -> agree(reader, path, on))
        .value();
  }

  private void tally(ResponseEntity<JsonNode> response, int count, boolean agreed) {
    assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(200);
    assertThat(response.getBody())
        .isEqualTo(json.createObjectNode().put("agreements", count).put("agreed", agreed));
  }

  @Test
  void setsServiceAgreementPerDeviceAndCascadesDeletion() throws Exception {
    long id = reportId();
    String path = id + "/agreement";
    tally(measured("post-off", path, false), 0, false);
    tally(measured("post-on", path, true), 1, true);
    tally(measured("post-on", path, true), 1, true);
    tally(agree(author, path, true), 2, true);
    tally(measured("post-off", path, false), 1, false);
    tally(measured("post-off", path, false), 1, false);
    noContent(delete(author, id));
    rejected(agree(author, path, true), 404, "not_found");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM community_agreements WHERE post_id = ?", Long.class, id))
        .isZero();
  }

  @Test
  void rejectsZeroMissingAndMurmurIds() {
    long murmur = created(post(author.token(), null, draft())).path("id").asLong();
    rejected(agree(reader, murmur + "/agreement", true), 403, "forbidden");
    rejected(
        agree(reader, "0/agreement?line=" + LINE + "&issuedAt=" + ISSUED, true), 404, "not_found");
    rejected(agree(reader, Long.MAX_VALUE + "/agreement", true), 404, "not_found");
  }

  @Test
  void refusesChangesAtExpiry() throws Exception {
    String path = reportId() + "/agreement";
    clock.set(END.minusNanos(1000));
    tally(agree(reader, path, true), 1, true);
    clock.set(END);
    rejected(measured("expired", path, false), 404, "not_found");
    rejected(agree(author, path, true), 404, "not_found");
  }

  @Test
  void agreementDoesNotRevealTheAuthorToSomeoneWhoBlockedThem() throws Exception {
    String path = reportId() + "/agreement";
    blockAuthor();
    tally(agree(reader, path, true), 1, true);
  }

  @Test
  void rejectsAgreementsOnAnotherServiceByAnAnonymouslyBlockedAuthor() throws Exception {
    long first = reportId();
    clock.set(NOW.plusSeconds(5));
    String path = reportId() + "/agreement";
    noContent(block(reader, first));
    rejected(measured("anonymous-block", path, true), 404, "not_found");
    rejected(measured("anonymous-block", path, false), 404, "not_found");
    tally(agree(author, path, false), 0, false);
  }

  @Test
  void rejectsReportedServices() throws Exception {
    long id = reportId();
    String path = id + "/agreement";
    noContent(report(reader, id, "spam"));
    rejected(measured("reported", path, true), 404, "not_found");
    tally(agree(author, path, true), 1, true);
  }

  @Test
  void keepsEachLineAndAnnouncementSeparate() throws Exception {
    String path = official(LINE, ISSUED);
    String previous = official(LINE, ISSUED.minusMillis(1));
    String otherLine = official("9e3fb91cbf", ISSUED);
    tally(measured("official-on", path, true), 1, true);
    tally(measured("official-on", path, true), 1, true);
    tally(agree(author, path, true), 2, true);
    tally(agree(reader, previous, false), 0, false);
    tally(agree(reader, otherLine, true), 1, true);
    tally(agree(reader, previous, true), 1, true);
    tally(measured("official-off", path, false), 1, false);
    tally(measured("official-off", path, false), 1, false);
    tally(agree(author, previous, true), 2, true);
    tally(agree(author, otherLine, true), 2, true);
  }

  @Test
  void checksOfficialLineAndTimeWindow() throws Exception {
    clock.set(ISSUED);
    for (String invalid :
        List.of(
            official("ffffffffff", ISSUED),
            official(LINE, ISSUED.plusMillis(1)),
            official(LINE, ISSUED.minusSeconds(86400)),
            official(LINE, ISSUED.minusNanos(1)))) {
      rejected(measured("invalid", invalid, true), 404, "not_found");
    }
    tally(agree(reader, official(LINE, ISSUED), true), 1, true);
    tally(agree(reader, official(LINE, ISSUED.minusSeconds(86400).plusMillis(1)), true), 1, true);
  }

  @Test
  void requiresDeviceAndAgreementParameters() throws Exception {
    for (var path : List.of(reportId() + "/agreement", official(LINE, ISSUED))) {
      rejected(
          contracts.capture("community-agreement-anonymous", () -> agree(null, path, true)).value(),
          401,
          "unauthorized");
      rejected(put(reader, path), 400, "missing_parameter");
      rejected(
          put(reader, path + (path.contains("?") ? "&" : "?") + "on=maybe"), 400, "type_mismatch");
    }
    rejected(put(reader, "official/agreement?on=true&line=" + LINE), 400, "missing_parameter");
    rejected(
        put(reader, "official/agreement?on=true&issuedAt=" + ISSUED), 400, "missing_parameter");
    rejected(
        put(reader, "official/agreement?on=true&line=" + LINE + "&issuedAt=bad"),
        400,
        "type_mismatch");
  }

  @Test
  void limitsOfficialRequestsPerDeviceAndMinute() {
    String path = official(LINE, ISSUED);
    for (int i = 0; i < 30; i++) tally(agree(reader, path, true), 1, true);
    rejected(agree(reader, path, true), 429, "cooldown");
    tally(agree(author, path, true), 2, true);
    clock.set(NOW.plusSeconds(60));
    tally(agree(reader, path, false), 1, false);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void concurrentAgreementsAreIdempotent(boolean notice) throws Exception {
    String path = notice ? official(LINE, ISSUED) : reportId() + "/agreement";
    try (var pool = Executors.newFixedThreadPool(2)) {
      for (var pair : List.of(List.of(true, true), List.of(false, false), List.of(false, true))) {
        var barrier = new CyclicBarrier(2);
        var attempts =
            pair.stream()
                .map(
                    on ->
                        pool.submit(
                            () -> {
                              barrier.await(10, TimeUnit.SECONDS);
                              return agree(reader, path, on);
                            }))
                .toList();
        for (int i = 0; i < pair.size(); i++) {
          boolean on = pair.get(i);
          tally(attempts.get(i).get(15, TimeUnit.SECONDS), on ? 1 : 0, on);
        }
      }
    }
    tally(agree(reader, path, false), 0, false);
    tally(agree(author, path, true), 1, true);
  }

  private static void noContent(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(204);
    assertThat(response.getBody()).isNull();
  }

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

  private ResponseEntity<JsonNode> get(Member member, String suffix) {
    return send(member, client.get().uri("/api/community" + suffix));
  }

  private JsonNode page(Member member, String suffix) {
    var response = get(member, suffix);
    assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(200);
    return response.getBody();
  }

  @Test
  void feedCombinesAnonymousItemsAndOnlyFirstPageOfficialTallies() throws Exception {
    long service = reportId();
    long root = publish(reader, null);
    clock.set(NOW.plusSeconds(5));
    long reply = publish(reader, root);
    publish(author, root);
    tally(agree(reader, service + "/agreement", true), 1, true);
    tally(agree(author, service + "/agreement", true), 2, true);
    tally(agree(author, official(LINE, ISSUED), true), 1, true);
    tally(agree(reader, official(LINE, ISSUED), true), 2, true);
    tally(agree(author, official(LINE, NOW), true), 1, true);
    tally(agree(author, official("9e3fb91cbf", ISSUED), true), 1, true);

    var feed =
        contracts
            .capture("community-feed-page", () -> get(reader, "?lines=abcdef," + LINE))
            .value()
            .getBody();
    assertThat(feed.propertyNames()).containsExactlyInAnyOrder("items", "next", "official");
    assertThat(feed.path("next").isNull()).isTrue();
    assertThat(feed.path("items").size()).isEqualTo(2);
    var first = feed.at("/items/0");
    assertThat(first.path("id").asLong()).isEqualTo(root);
    assertThat(first.path("mine").asBoolean()).isTrue();
    assertThat(first.path("replies").asInt()).isEqualTo(2);
    assertThat(feed.at("/items/1"))
        .isEqualTo(
            json.readTree(
                """
      {"id":%d,"parentId":null,"line":"72d0b41dc2","kind":"service","source":"user",
       "status":"delay","body":"","createdAt":"%s","expiresAt":"%s",
       "agreements":2,"agreed":true,"replies":0,"mine":false,"originalPoster":false}
      """
                    .formatted(service, NOW, END)));
    assertThat(feed.path("official"))
        .isEqualTo(
            json.readTree(
                """
        [{"line":"72d0b41dc2","issuedAt":"%s","agreements":1,"agreed":false},
         {"line":"72d0b41dc2","issuedAt":"%s","agreements":2,"agreed":true}]
        """
                    .formatted(NOW, ISSUED)));
    var replies = page(author, "/" + root + "/replies");
    assertThat(replies.at("/items/0/mine").asBoolean()).isTrue();
    assertThat(replies.at("/items/0/originalPoster").asBoolean()).isFalse();
    assertThat(replies.at("/items/1/id").asLong()).isEqualTo(reply);
    assertThat(replies.at("/items/1/originalPoster").asBoolean()).isTrue();
    assertThat(replies.at("/items/1/mine").asBoolean()).isFalse();
    assertThat(replies.path("official").size()).isZero();
    assertThat(page(reader, "?kind=murmur").path("official").size()).isZero();
    assertThat(page(reader, "?before=" + root).path("official").size()).isZero();
    assertThat(page(reader, "?lines=abcdef").path("items").size()).isZero();
    var guest =
        contracts
            .capture("community-feed-service", () -> get(null, "?kind=service"))
            .value()
            .getBody();
    assertThat(guest.path("items").size()).isOne();
    assertThat(guest.at("/items/0/agreements").asInt()).isEqualTo(2);
    assertThat(guest.at("/items/0/replies").asInt()).isZero();
    assertThat(guest.at("/items/0/agreed").asBoolean()).isFalse();
    assertThat(guest.path("official").size()).isEqualTo(3);
    rejected(get(reader, "/" + reply + "/replies"), 404, "not_found");
    rejected(get(reader, "/" + service + "/replies"), 404, "not_found");
    rejected(get(reader, "?before=bad"), 400, "type_mismatch");
  }

  @Test
  void feedHonorsTheSameMicrosecondWindowEvenWithoutItems() {
    long root = publish(author, null);
    publish(reader, root);
    tally(agree(reader, official(LINE, NOW), true), 1, true);
    clock.set(NOW.minusNanos(1000));
    assertThat(page(null, "").path("items").size()).isZero();
    assertThat(page(null, "").path("official").size()).isZero();
    rejected(get(reader, "/" + root + "/replies"), 404, "not_found");
    clock.set(END.minusNanos(1000));
    assertThat(page(null, "").at("/items/0/replies").asInt()).isOne();
    assertThat(page(null, "/" + root + "/replies").path("items").size()).isOne();
    assertThat(page(null, "?kind=service").path("official").size()).isOne();
    clock.set(END);
    assertThat(page(reader, "").path("items").size()).isZero();
    assertThat(page(reader, "").path("official").size()).isZero();
    rejected(get(reader, "/" + root + "/replies"), 404, "not_found");
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void feedSkipsAnEntireBlockedPageBeforeLimiting(boolean replies) throws Exception {
    Long root = replies ? publish(reader, null) : null;
    String path = replies ? "/" + root + "/replies" : "";
    var visible = new ArrayList<Long>();
    var unwanted = new ArrayList<Long>();
    for (int i = 0; i < 61; i++) {
      clock.set(NOW.plusSeconds((i + 1) * 5L));
      if (i > 0 && i <= 30) unwanted.add(publish(author, root));
      else visible.add(publish(reader, root));
    }
    clock.set(NOW.plusSeconds(310));
    noContent(report(reader, publish(author, root), "spam"));
    noContent(block(reader, unwanted.getFirst()));
    var first =
        contracts
            .capture(
                replies ? "community-feed-replies" : "community-feed-full", () -> get(reader, path))
            .value()
            .getBody();
    assertThat(first.path("items").size()).isEqualTo(30);
    for (int i = 0; i < 30; i++)
      assertThat(first.path("items").path(i).path("id").asLong()).isEqualTo(visible.get(30 - i));
    assertThat(first.path("next").asLong()).isEqualTo(visible.get(1));
    var last = page(reader, path + "?before=" + visible.get(1));
    assertThat(last.path("items").size()).isOne();
    assertThat(last.at("/items/0/id").asLong()).isEqualTo(visible.getFirst());
    assertThat(last.path("next").isNull()).isTrue();
    if (replies) assertThat(page(reader, "").at("/items/0/replies").asInt()).isEqualTo(31);
  }

  @ParameterizedTest
  @ValueSource(strings = {"anonymous", "report"})
  void feedAppliesPersonalFiltersToParentsAndCounts(String filter) throws Exception {
    long root = publish(author, null);
    long mine = publish(reader, null);
    clock.set(NOW.plusSeconds(5));
    long reply = publish(author, mine);
    publish(reader, root);
    switch (filter) {
      case "anonymous" -> noContent(block(reader, root));
      default -> {
        noContent(report(reader, root, "spam"));
        noContent(report(reader, reply, "spam"));
      }
    }
    var feed = page(reader, "");
    assertThat(feed.path("items").size()).isOne();
    assertThat(feed.at("/items/0/id").asLong()).isEqualTo(mine);
    assertThat(feed.at("/items/0/replies").asInt()).isZero();
    assertThat(page(reader, "/" + mine + "/replies").path("items").size()).isZero();
    rejected(get(reader, "/" + root + "/replies"), 404, "not_found");
    assertThat(page(null, "/" + root + "/replies").path("items").size()).isOne();
    assertThat(page(null, "").at("/items/0/replies").asInt()).isOne();
  }

  @Test
  void blockingAKnownPersonDoesNotRevealWhichAnonymousPostsTheyWrote() {
    long root = publish(author, null);
    long mine = publish(reader, null);
    clock.set(NOW.plusSeconds(5));
    publish(author, mine);
    var feed = page(reader, "");
    var replies = page(reader, "/" + mine + "/replies");
    var thread = page(reader, "/" + root + "/replies");
    blockAuthor();
    assertThat(page(reader, "")).isEqualTo(feed);
    assertThat(page(reader, "/" + mine + "/replies")).isEqualTo(replies);
    assertThat(page(reader, "/" + root + "/replies")).isEqualTo(thread);
    noContent(report(reader, root, "spam"));
  }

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
