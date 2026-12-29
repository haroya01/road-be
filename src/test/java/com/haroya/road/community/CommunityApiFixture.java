package com.haroya.road.community;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.moderation.fixture.ReportFixture;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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

abstract class CommunityApiFixture {
  static final Instant NOW = Instant.parse("2026-12-22T01:02:03.123456Z");
  static final Instant ISSUED = Instant.parse("2026-12-22T01:02:03.123Z");
  static final Instant END = NOW.plusSeconds(86400);
  static final String LINE = "72d0b41dc2";
  @MockitoSpyBean CommunityPostRepository posts;
  @MockitoSpyBean CommunityBlockRepository anonymousBlocks;
  @Autowired TransactionTemplate transactions;
  @Autowired TestClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired JsonMapper json;
  @Autowired QueryContracts contracts;
  RestClient client;
  private DeviceFixture devices;
  private final List<UUID> members = new ArrayList<>();
  Member author;
  Member reader;

  record Member(String token, String mark, UUID id) {}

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

  Member register(String name) throws Exception {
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

  ObjectNode draft() {
    var draft =
        json.createObjectNode().put("line", LINE).put("kind", "murmur").put("body", "各駅停車で一駅");
    draft
        .putObject("access")
        .put("line", LINE)
        .put("event", "here")
        .put("at", clock.instant().toString());
    return draft;
  }

  ObjectNode service() {
    return draft().put("kind", "service").put("status", "delay").put("body", "");
  }

  ResponseEntity<JsonNode> post(String token, Long parent, ObjectNode draft) {
    var request =
        client.post().uri("/api/community" + (parent == null ? "" : "/" + parent + "/replies"));
    if (token != null) request.headers(h -> h.setBearerAuth(token));
    return request.body(draft).retrieve().toEntity(JsonNode.class);
  }

  static JsonNode created(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(201);
    var item = response.getBody();
    assertThat(item.path("id").asLong()).isPositive();
    return item;
  }

  static void rejected(ResponseEntity<JsonNode> response, int code, String reason) {
    assertThat(response.getStatusCode().value()).isEqualTo(code);
    assertThat(response.getBody().path("error").asString()).isEqualTo(reason);
  }

  void blockAuthor() {
    noContent(send(reader, client.put().uri("/api/people/{mark}/block", author.mark())));
  }

  String official(String line, Instant issued) {
    return "official/agreement?line=" + line + "&issuedAt=" + issued;
  }

  long reportId() {
    return created(post(author.token(), null, service())).path("id").asLong();
  }

  ResponseEntity<JsonNode> put(Member member, String path) {
    return send(member, client.put().uri("/api/community/" + path));
  }

  long publish(Member writer, Long parent) {
    return created(post(writer.token(), parent, draft())).path("id").asLong();
  }

  ResponseEntity<JsonNode> delete(Member member, long id) {
    return send(member, client.delete().uri("/api/community/{id}", id));
  }

  ResponseEntity<JsonNode> block(Member member, long id) {
    return send(member, client.put().uri("/api/community/{id}/block", id));
  }

  ResponseEntity<JsonNode> report(Member member, long id, String reason) {
    return send(
        member,
        client.post().uri("/api/community/{id}/reports", id).body(Map.of("reason", reason)));
  }

  ResponseEntity<JsonNode> send(Member member, RestClient.RequestHeadersSpec<?> request) {
    if (member != null) request.headers(h -> h.setBearerAuth(member.token()));
    return request.retrieve().toEntity(JsonNode.class);
  }

  ResponseEntity<JsonNode> agree(Member member, String path, boolean on) {
    return put(member, path + (path.contains("?") ? "&" : "?") + "on=" + on);
  }

  void tally(ResponseEntity<JsonNode> response, int count, boolean agreed) {
    assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(200);
    assertThat(response.getBody())
        .isEqualTo(json.createObjectNode().put("agreements", count).put("agreed", agreed));
  }

  static void noContent(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(204);
    assertThat(response.getBody()).isNull();
  }

  ResponseEntity<JsonNode> get(Member member, String suffix) {
    return send(member, client.get().uri("/api/community" + suffix));
  }

  JsonNode page(Member member, String suffix) {
    var response = get(member, suffix);
    assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(200);
    return response.getBody();
  }
}
