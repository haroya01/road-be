package com.haroya.road.legacy;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.fixture.ReportFixture;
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

abstract class NoteApiFixture {
  static final Instant AT = Instant.parse("2026-12-22T01:02:03Z");
  @Autowired JdbcTemplate jdbc;
  @Autowired JsonMapper json;
  @Autowired QueryContracts contracts;
  @Autowired TransactionTemplate transactions;
  @Autowired ReportIntake reports;
  @MockitoSpyBean DeviceDirectory directory;
  @MockitoSpyBean NoteQuery query;
  RestClient client;
  private DeviceFixture devices;
  private final List<Member> members = new ArrayList<>();
  Member reader;
  Member writer;

  record Member(UUID id, String mark, String token) {}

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

  long note(Member author, Long parent) {
    return note(author, parent, "s000001", "service", AT);
  }

  long note(Member author, Long parent, String station, String category, Instant time) {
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

  void like(Member member, long id) {
    jdbc.update(
        "INSERT INTO note_likes (note_id, device_id) VALUES (?, UUID_TO_BIN(?))",
        id,
        member.id().toString());
  }

  void report(long id) {
    transactions.executeWithoutResult(
        status ->
            reports.accept(reader.id(), ReportIntake.Kind.NOTE, Long.toString(id), "spam", null));
  }

  Member blocked() throws Exception {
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

  ResponseEntity<JsonNode> get(Member viewer, String suffix) {
    var request = client.get().uri("/notes" + suffix);
    if (viewer != null) request.headers(h -> h.setBearerAuth(viewer.token()));
    return request.retrieve().toEntity(JsonNode.class);
  }

  static JsonNode page(ResponseEntity<JsonNode> response, Long... expected) {
    assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(200);
    var body = response.getBody();
    assertThat(body.path("notes").isArray()).isTrue();
    assertThat(body.path("notes")).extracting(n -> n.path("id").asLong()).containsExactly(expected);
    return body;
  }
}
