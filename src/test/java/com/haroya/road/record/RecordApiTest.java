package com.haroya.road.record;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.record.api.PublicRecords;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.AfterReturningAdvice;
import org.springframework.aop.framework.Advised;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class RecordApiTest {
  private static final Instant START = Instant.parse("2026-12-01T18:00:00.123456Z");
  private static final String PATH = "/api/me/record";
  private static final String FERRY = "jr-miyajima|miyajimaguchi-pier|miyajima-pier";
  private static final String EMPTY =
      """
      {"ridden":[],"visited":[]}
      """;
  private static final String DATED =
      """
      {"ridden":["%s","%s"],"visited":["miyajima-pier","miyajima-pier"],
       "journeys":[{"day":"2024-02-29","km":2.5,"time":"12:34","route":["private"]},
                   {"day":"2026-12-02"},{"day":"2024-02-29"}]}
      """
          .formatted(FERRY, FERRY);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired JdbcTemplate jdbc;
  @Autowired TestClock clock;
  @Autowired QueryContracts contracts;
  private DeviceFixture devices;
  private RestClient client;
  private String bearer;
  private UUID device;

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(START);
    devices = new DeviceFixture(jdbc);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    var issued =
        client
            .post()
            .uri("/api/devices")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("nickname", UUID.randomUUID().toString().substring(0, 12)))
            .retrieve()
            .body(JsonNode.class);
    String token = issued.path("token").asString();
    byte[] hash =
        MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    device = devices.idFor(hash);
    bearer = "Bearer " + token;
  }

  @AfterEach
  void cleanup() {
    if (device != null) {
      jdbc.update("DELETE FROM device_records WHERE device = UUID_TO_BIN(?)", device.toString());
    }
    devices.close();
  }

  @Test
  void storesOnlyDistinctMapKeysAndDescendingServiceDays() throws Exception {
    var result = contracts.capture("record-put-first", () -> put(DATED)).value();
    assertResponse(
        result,
        200,
        """
        {"updatedAt":"2026-12-01T18:00:00.123456Z","ridden":1,"visited":1}
        """);
    assertThat(snapshot())
        .isEqualTo(
            JSON.readTree(
                """
        {"ridden":["%s"],"visited":["miyajima-pier"],"journeys":[{"day":"2026-12-02"},{"day":"2024-02-29"}]}
        """
                    .formatted(FERRY)));
  }

  @ParameterizedTest
  @ValueSource(strings = {EMPTY, "{\"ridden\":[],\"visited\":[],\"journeys\":[]}"})
  void replacementClearsDatesAtFiveSeconds(String replacement) throws Exception {
    assertThat(put(DATED).getStatusCode().value()).isEqualTo(200);
    var before = snapshot();
    clock.set(START.plusSeconds(5).minusNanos(1000));
    var tooEarly = contracts.capture("record-put-cooldown", () -> put(replacement)).value();
    assertResponse(tooEarly, 429, "{\"error\":\"cooldown\"}");
    assertThat(snapshot()).isEqualTo(before);
    clock.set(START.plusSeconds(5));
    var updated = contracts.capture("record-put-replace", () -> put(replacement)).value();
    assertResponse(
        updated,
        200,
        """
        {"updatedAt":"2026-12-01T18:00:05.123456Z","ridden":0,"visited":0}
        """);
    assertThat(snapshot())
        .isEqualTo(
            JSON.readTree(
                """
        {"ridden":[],"visited":[],"journeys":[]}
        """));
    clock.set(START.plusSeconds(6));
    assertThat(put(DATED).getStatusCode().value()).isEqualTo(429);
    clock.set(START.plusSeconds(12));
    assertThat(put(DATED).getStatusCode().value()).isEqualTo(200);
    assertThat(snapshot()).isEqualTo(before);
  }

  @Test
  void withdrawalIsImmediateAndIdempotent() throws Exception {
    assertThat(put(DATED).getStatusCode().value()).isEqualTo(200);
    for (String scope : List.of("record-delete-present", "record-delete-absent")) {
      var response = contracts.capture(scope, () -> delete(bearer)).value();
      assertThat(response.getStatusCode().value()).isEqualTo(204);
      assertThat(response.getBody()).isNull();
      assertThat(count()).isZero();
    }
    assertThat(put(EMPTY).getStatusCode().value()).isEqualTo(200);
  }

  @Test
  void requiresDeviceForBothWrites() throws Exception {
    String unknown = "Bearer " + UUID.randomUUID();
    assertThat(put(DATED).getStatusCode().value()).isEqualTo(200);
    var before = snapshot();
    assertResponse(
        contracts.capture("record-put-unknown", () -> put(unknown, EMPTY)).value(),
        401,
        "{\"error\":\"unauthorized\"}");
    assertResponse(
        contracts.capture("record-delete-unknown", () -> delete(unknown)).value(),
        401,
        "{\"error\":\"unauthorized\"}");
    assertThat(
            client
                .put()
                .uri(PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .body(EMPTY)
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(401);
    assertThat(client.delete().uri(PATH).retrieve().toBodilessEntity().getStatusCode().value())
        .isEqualTo(401);
    assertThat(snapshot()).isEqualTo(before);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"ridden\":[],\"visited\":{},\"journeys\":[]}",
        "{\"ridden\":[],\"visited\":[],\"journeys\":{}}",
        "{\"ridden\":[],\"visited\":[],\"journeys\":[{\"day\":20261201}]}",
        "{}",
        "{\"visited\":[]}",
        "{\"ridden\":[]}",
        "{\"ridden\":[null],\"visited\":[]}",
        "{\"ridden\":[],\"visited\":[null]}",
        "{\"ridden\":[],\"visited\":[\"s123\"]}",
        "{\"ridden\":[],\"visited\":[\"a b\"]}",
        "{\"ridden\":[\"wrong|s000001|s000002\"],\"visited\":[]}",
        "{\"ridden\":[\"0123456789|s000001|\"],\"visited\":[]}",
        "{\"ridden\":[\"0123456789|s000001|s000002|s000003\"],\"visited\":[]}",
        "{\"ridden\":[],\"visited\":[],\"journeys\":[null]}",
        "{\"ridden\":[],\"visited\":[],\"journeys\":[{\"km\":1}]}"
      })
  void rejectsMalformedSnapshots(String body) throws Exception {
    var invalid = contracts.capture("record-put-invalid", () -> put(body)).value();
    assertResponse(invalid, 400, "{\"error\":\"record\"}");
    assertThat(count()).isZero();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"2026-12-03", "2025-02-29", "2026-2-01", "2026-12-01T00:00:00Z", "0000-01-01", ""})
  void invalidDayCannotOverwriteAPublishedSnapshot(String day) {
    assertThat(put(DATED).getStatusCode().value()).isEqualTo(200);
    var before = snapshot();
    clock.set(START.plusSeconds(10));
    assertResponse(put(DATED.replace("2024-02-29", day)), 400, "{\"error\":\"record\"}");
    assertThat(snapshot()).isEqualTo(before);
  }

  @Test
  void serviceDayBeginsAtThreeInTokyo() {
    Instant boundary = Instant.parse("2026-12-01T18:00:00Z");
    clock.set(boundary.minusNanos(1000));
    assertResponse(put(DATED), 400, "{\"error\":\"record\"}");
    clock.set(boundary);
    assertThat(put(DATED).getStatusCode().value()).isEqualTo(200);
  }

  @Test
  void checksInputLimitsBeforeDeduplication() {
    var hops = Collections.nCopies(12001, FERRY);
    var stations = Collections.nCopies(10001, "miyajima-pier");
    assertResponse(
        put(Map.of("ridden", hops, "visited", List.of())), 400, "{\"error\":\"record\"}");
    assertResponse(
        put(Map.of("ridden", List.of(), "visited", stations)), 400, "{\"error\":\"record\"}");
    assertThat(count()).isZero();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void maximumSnapshotRoundTripsThroughMysqlJson(boolean existing, @Autowired PublicRecords reads)
      throws Exception {
    var hops = new ArrayList<>(List.of(FERRY));
    var stations = new ArrayList<>(List.of("miyajima-pier", "miyajimaguchi-pier"));
    for (int i = 1; i < 12000; i++) hops.add("0123456789|s%06d|s%06d".formatted(i, i + 1));
    for (int i = 1; i <= 9998; i++) stations.add("s%06d".formatted(i));
    var body =
        Map.of(
            "ridden", hops, "visited", stations, "journeys", List.of(Map.of("day", "2026-12-01")));
    if (existing) {
      assertThat(put(EMPTY).getStatusCode().value()).isEqualTo(200);
    }
    clock.set(START.plusSeconds(5));
    String scope = existing ? "record-put-maximum" : "record-put-maximum-first";
    var result = contracts.capture(scope, () -> put(body)).value();
    assertResponse(
        result,
        200,
        """
        {"updatedAt":"2026-12-01T18:00:05.123456Z","ridden":12000,"visited":10000}
        """);
    assertThat(contracts.capture("record-content-maximum", () -> reads.content(device)).value())
        .contains(
            new PublicRecords.Content(
                hops,
                stations,
                List.of(new PublicRecords.Journey("2026-12-01")),
                START.plusSeconds(5)));
    var stored = snapshot();
    assertThat(stored).isEqualTo(JSON.valueToTree(body));
    assertThat(JSON.treeToValue(stored, RecordSnapshot.class))
        .isEqualTo(
            new RecordSnapshot(hops, stations, List.of(new PublicRecords.Journey("2026-12-01"))));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void twoConnectionsReadingTheSameRevisionHaveOneWinner(
      boolean existing, @Autowired RecordRepository records) throws Exception {
    if (existing) {
      assertThat(put(EMPTY).getStatusCode().value()).isEqualTo(200);
      clock.set(START.plusSeconds(5));
    }
    var repository = (Advised) records;
    var connections = ConcurrentHashMap.<Long>newKeySet();
    var barrier = new CyclicBarrier(2);
    AfterReturningAdvice afterRead =
        (value, method, args, target) -> {
          if (method.getName().equals("revisionOf")) {
            connections.add(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
            barrier.await(10, TimeUnit.SECONDS);
          }
        };
    repository.addAdvice(0, afterRead);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> put(DATED));
      var second = executor.submit(() -> put(EMPTY));
      var a = first.get(20, TimeUnit.SECONDS);
      var b = second.get(20, TimeUnit.SECONDS);
      assertThat(connections).hasSize(2);
      assertThat(List.of(a.getStatusCode().value(), b.getStatusCode().value()))
          .containsExactlyInAnyOrder(200, 429);
      boolean won = a.getStatusCode().value() == 200;
      assertResponse(won ? b : a, 429, "{\"error\":\"cooldown\"}");
      assertThat(snapshot().path("visited").size()).isEqualTo(won ? 1 : 0);
      assertThat(
              jdbc.queryForObject(
                  "SELECT revision FROM device_records WHERE device = UUID_TO_BIN(?)",
                  Long.class,
                  device.toString()))
          .isEqualTo(existing ? 1L : 0L);
    } finally {
      repository.removeAdvice(afterRead);
    }
  }

  @Test
  void erasedDeviceIsRejectedBeforeInsert(@Autowired Records records) {
    assertThatThrownBy(() -> records.replace(UUID.randomUUID(), JSON.readTree(EMPTY)))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.status().value()).isEqualTo(401))
        .hasMessage("unauthorized");
  }

  private long count() {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM device_records WHERE device = UUID_TO_BIN(?)",
        Long.class,
        device.toString());
  }

  private JsonNode snapshot() {
    return JSON.readTree(
        jdbc.queryForObject(
            """
        SELECT JSON_OBJECT('ridden', ridden, 'visited', visited, 'journeys', journeys)
        FROM device_records WHERE device = UUID_TO_BIN(?)
        """,
            String.class,
            device.toString()));
  }

  private ResponseEntity<JsonNode> put(Object body) {
    return put(bearer, body);
  }

  private ResponseEntity<JsonNode> put(String auth, Object body) {
    return client
        .put()
        .uri(PATH)
        .header(HttpHeaders.AUTHORIZATION, auth)
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .retrieve()
        .toEntity(JsonNode.class);
  }

  private ResponseEntity<JsonNode> delete(String auth) {
    return client
        .delete()
        .uri(PATH)
        .header(HttpHeaders.AUTHORIZATION, auth)
        .retrieve()
        .toEntity(JsonNode.class);
  }

  private static void assertResponse(ResponseEntity<JsonNode> result, int status, String json) {
    assertThat(result.getStatusCode().value()).isEqualTo(status);
    assertThat(result.getBody()).isEqualTo(JSON.readTree(json));
  }
}
