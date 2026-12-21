package com.haroya.road.device;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import io.queryaudit.core.contract.CapturedQueries;
import io.queryaudit.core.contract.QueryContractScope;
import io.queryaudit.core.detector.MissingIndexDetector;
import io.queryaudit.mysql.MySqlIndexMetadataProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "query-audit.contracts.path=src/test/resources/query-contracts")
class DeviceApiTest {
  @Container @ServiceConnection static final MySQLContainer mysql = new MySQLContainer("mysql:8.4");
  private static final Instant START = Instant.parse("2026-01-01T00:00:00.123456Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @MockitoBean Clock clock;
  @Autowired JdbcTemplate jdbc;
  private RestClient client;

  @BeforeEach
  void setup(@LocalServerPort int port) {
    jdbc.update("DELETE FROM devices");
    when(clock.instant()).thenReturn(START);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
  }

  @Test
  void assignedUuidIsNewOnlyUntilPersisted(
      @Autowired DeviceRepository repository, @Autowired DeviceHashes hashes) {
    UUID id = UUID.randomUUID();
    var device =
        new Device(
            id,
            DeviceHashes.tokenHash(UUID.randomUUID()),
            new Nickname("Tokyo"),
            hashes.mark(id),
            LocalDateTime.ofInstant(START, ZoneOffset.UTC));
    assertThat(device.isNew()).isTrue();
    assertThat(repository.saveAndFlush(device)).isSameAs(device);
    assertThat(device.isNew()).isFalse();

    UUID stored =
        UUID.fromString(jdbc.queryForObject("SELECT BIN_TO_UUID(id) FROM devices", String.class));
    assertThat(stored).isEqualTo(id);
    Device loaded = repository.findById(stored).orElseThrow();
    assertThat(loaded.getId()).isEqualTo(id);
    assertThat(loaded.isNew()).isFalse();
  }

  @Test
  void deviceLifecycleAndQueries(@Autowired QueryContractScope contracts) throws Exception {
    var registration = contracts.capture("device-register", () -> register("　か\u3099🚃 "));
    var issued = registration.value().getBody();
    String token = issued.path("token").asString();
    String mark = issued.path("mark").asString();
    assertThat(UUID.fromString(token).version()).isEqualTo(4);
    assertThat(mark).matches("[0-9a-f]{16}");
    assertResponse(
        registration.value(),
        201,
        """
        {"token":"%s","nickname":"が🚃","mark":"%s"}
        """
            .formatted(token, mark));
    verifyQueries(contracts, registration);
    byte[] hash = DeviceHashes.tokenHash(UUID.fromString(token));
    assertThat(jdbc.queryForObject("SELECT token_hash FROM devices", byte[].class)).isEqualTo(hash);

    var rename = contracts.capture("device-rename", () -> rename("Bearer " + token, " Ｔaro "));
    assertResponse(
        rename.value(),
        200,
        """
        {"nickname":"Ｔaro","mark":"%s"}
        """
            .formatted(mark));
    verifyQueries(contracts, rename);

    var me = contracts.capture("device-me", () -> me("Bearer " + token));
    assertResponse(
        me.value(),
        200,
        """
        {"nickname":"Ｔaro","mark":"%s","recordPublic":false,"recordUpdatedAt":null}
        """
            .formatted(mark));
    verifyQueries(contracts, me);

    try (var connection = jdbc.getDataSource().getConnection()) {
      var indexes = new MySqlIndexMetadataProvider().getIndexMetadata(connection);
      assertThat(indexes.hasUniqueIndexOn("devices", "token_hash")).isTrue();
      assertThat(indexes.hasUniqueIndexOn("devices", "mark")).isTrue();
      assertThat(indexes.hasUniqueIndexOn("devices", "nickname_key")).isTrue();
      assertThat(new MissingIndexDetector().evaluate(me.queries(), indexes)).isEmpty();
    }
    var plan = jdbc.queryForMap("EXPLAIN " + me.queries().getFirst().sql(), hash);
    assertThat(plan).containsEntry("key", "devices_token_hash").containsEntry("type", "const");
    assertThat(((Number) plan.get("rows")).intValue()).isOne();
  }

  private void verifyQueries(QueryContractScope contracts, CapturedQueries<?> capture)
      throws Exception {
    contracts.verify(capture);
    var path = Path.of("src/test/resources/query-contracts", capture.contractId() + ".sql");
    assertThat(capture.queries())
        .extracting(q -> q.sql().strip().replaceAll("\\s+", " "))
        .containsExactlyElementsOf(Files.readAllLines(path));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {"Basic token", "Bearer invalid", "Bearer 00000000-0000-4000-8000-000000000001"})
  void rejectsMissingMalformedAndUnknownCredentials(String header) {
    registerToken("registered");
    assertResponse(me(header), 401, "{\"error\":\"unauthorized\"}");
    assertResponse(rename(header, "other"), 401, "{\"error\":\"unauthorized\"}");
    assertThat(jdbc.queryForObject("SELECT nickname FROM devices", String.class))
        .isEqualTo("registered");
  }

  @Test
  void validatesBothNicknameRequests() {
    String bearer = "Bearer " + registerToken("valid");
    String length = "{\"error\":\"nickname_length\",\"max\":12}";
    assertResponse(register("🚃".repeat(13)), 400, length);
    assertResponse(rename(bearer, "　 "), 400, length);
    assertResponse(post("{}"), 400, length);
    String control = "{\"error\":\"nickname_control\"}";
    assertResponse(register("ab\tcd"), 400, control);
    assertResponse(rename(bearer, "ab\ncd"), 400, control);
    assertResponse(post("{"), 400, "{\"error\":\"body_unreadable\"}");
    assertResponse(
        send(
            client
                .patch()
                .uri("/api/devices/me")
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{")),
        400,
        "{\"error\":\"body_unreadable\"}");
  }

  @Test
  void mysqlBinaryComparisonLeavesCaseAndCompositionToTheApplication() {
    for (String variant : List.of("É", "e\u0301", "e")) {
      assertThat(
              jdbc.queryForObject(
                  "SELECT _utf8mb4'é' COLLATE utf8mb4_0900_ai_ci = ?", Boolean.class, variant))
          .isTrue();
      assertThat(
              jdbc.queryForObject(
                  "SELECT _utf8mb4'é' COLLATE utf8mb4_0900_bin = ?", Boolean.class, variant))
          .isFalse();
    }
  }

  @Test
  void renameAndProfileKeepTheMarkIssuedUnderAnEarlierPepper() {
    String bearer = "Bearer " + registerToken("before");
    UUID id =
        UUID.fromString(jdbc.queryForObject("SELECT BIN_TO_UUID(id) FROM devices", String.class));
    String previousMark = new DeviceHashes("previous-test").mark(id);
    jdbc.update(
        "UPDATE devices SET mark = ? WHERE id = UUID_TO_BIN(?)", previousMark, id.toString());
    assertThat(rename(bearer, "after").getBody().path("mark").asString()).isEqualTo(previousMark);
    assertThat(me(bearer).getBody().path("mark").asString()).isEqualTo(previousMark);
  }

  @Test
  void onlyTheNormalizedKeyDeterminesUniqueness() {
    String bearer = "Bearer " + registerToken("Taro");
    String taken = "{\"error\":\"nickname_taken\"}";
    assertResponse(register("ｔａｒｏ"), 409, taken);
    assertResponse(register("TARO"), 409, taken);
    registerToken("Taró");
    assertResponse(register("Taro\u0301"), 409, taken);
    registerToken("か");
    registerToken("が");
    registerToken("ﷺ".repeat(12));
    assertResponse(rename(bearer, "ＴＡＲÓ"), 409, taken);
    assertThat(rename(bearer, "taro").getStatusCode().value()).isEqualTo(200);
    assertResponse(rename(bearer, "か"), 409, taken);
  }

  @Test
  void cooldownEndsExactlyOneHourAfterSuccessfulRename() {
    String bearer = "Bearer " + registerToken("first");
    assertThat(rename(bearer, "second").getStatusCode().value()).isEqualTo(200);
    registerToken("first");
    when(clock.instant()).thenReturn(START.plusSeconds(3600).minusNanos(1000));
    assertResponse(
        rename(bearer, "third"), 429, "{\"error\":\"rename_cooldown\",\"seconds\":3600}");
    assertThat(me(bearer).getBody().path("nickname").asString()).isEqualTo("second");
    when(clock.instant()).thenReturn(START.plusSeconds(3600));
    assertThat(rename(bearer, "third").getStatusCode().value()).isEqualTo(200);
  }

  @Test
  void onlyOneConcurrentRegistrationWins() throws Exception {
    var responses = race(8, i -> register("Tokyo"));
    assertThat(responses).filteredOn(r -> r.getStatusCode().value() == 201).hasSize(1);
    assertThat(responses)
        .filteredOn(r -> r.getStatusCode().value() != 201)
        .hasSize(7)
        .allSatisfy(r -> assertResponse(r, 409, "{\"error\":\"nickname_taken\"}"));
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM devices", Long.class)).isOne();
  }

  @Test
  void concurrentRenamesCannotBypassCooldown() throws Exception {
    String bearer = "Bearer " + registerToken("before");
    var responses = race(4, i -> rename(bearer, "after" + i));
    assertThat(responses)
        .filteredOn(r -> r.getStatusCode().value() == 200)
        .singleElement()
        .satisfies(
            r ->
                assertThat(r.getBody().path("nickname"))
                    .isEqualTo(me(bearer).getBody().path("nickname")));
    assertThat(responses)
        .filteredOn(r -> r.getStatusCode().value() != 200)
        .hasSize(3)
        .allSatisfy(
            r -> assertResponse(r, 429, "{\"error\":\"rename_cooldown\",\"seconds\":3600}"));
  }

  private List<ResponseEntity<JsonNode>> race(
      int count, IntFunction<ResponseEntity<JsonNode>> request) throws Exception {
    var start = new CyclicBarrier(count);
    try (var executor = Executors.newFixedThreadPool(count)) {
      var futures =
          IntStream.range(0, count)
              .mapToObj(
                  i ->
                      executor.submit(
                          () -> {
                            start.await(10, TimeUnit.SECONDS);
                            return request.apply(i);
                          }))
              .toList();
      var responses = new ArrayList<ResponseEntity<JsonNode>>();
      for (var future : futures) {
        responses.add(future.get(20, TimeUnit.SECONDS));
      }
      return responses;
    }
  }

  private String registerToken(String nickname) {
    var response = register(nickname);
    assertThat(response.getStatusCode().value()).isEqualTo(201);
    return response.getBody().path("token").asString();
  }

  private ResponseEntity<JsonNode> register(String nickname) {
    return post(Map.of("nickname", nickname));
  }

  private ResponseEntity<JsonNode> post(Object body) {
    return send(
        client.post().uri("/api/devices").contentType(MediaType.APPLICATION_JSON).body(body));
  }

  private ResponseEntity<JsonNode> rename(String header, String nickname) {
    var request = client.patch().uri("/api/devices/me").contentType(MediaType.APPLICATION_JSON);
    if (header != null) request.header(HttpHeaders.AUTHORIZATION, header);
    return send(request.body(Map.of("nickname", nickname)));
  }

  private ResponseEntity<JsonNode> me(String header) {
    var request = client.get().uri("/api/me");
    if (header != null) request.header(HttpHeaders.AUTHORIZATION, header);
    return send(request);
  }

  private ResponseEntity<JsonNode> send(RestClient.RequestHeadersSpec<?> request) {
    return request.retrieve().toEntity(JsonNode.class);
  }

  private void assertResponse(ResponseEntity<JsonNode> response, int status, String body) {
    assertThat(response.getStatusCode().value()).isEqualTo(status);
    assertThat(response.getBody()).isEqualTo(JSON.readTree(body));
  }
}
