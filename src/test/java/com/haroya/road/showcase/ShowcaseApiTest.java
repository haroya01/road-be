package com.haroya.road.showcase;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class ShowcaseApiTest {
  private static final String PATH = "/me/cards";
  private static final String LEAVE =
      """
      {"action":"leave","eventId":"winter-2026","version":1}
      """;
  private static final Instant START = Instant.parse("2026-12-10T15:00:00Z");
  private static final Instant END = Instant.parse("2027-01-11T15:00:00Z");
  private static final Instant DEADLINE = Instant.parse("2027-01-14T15:00:00Z");
  @Autowired JdbcTemplate jdbc;
  @Autowired TestClock clock;
  @Autowired QueryContracts contracts;
  private final List<String> ids = new ArrayList<>();
  private DeviceFixture devices;
  private RestClient anonymous;
  private RestClient client;
  private String mark;

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(START);
    devices = new DeviceFixture(jdbc);
    anonymous =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api")
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    var owner = register();
    mark = owner.path("mark").asString();
    client =
        anonymous
            .mutate()
            .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + owner.path("token").asString())
            .build();
  }

  private JsonNode register() throws Exception {
    var issued =
        anonymous
            .post()
            .uri("/devices")
            .body(Map.of("nickname", UUID.randomUUID().toString().substring(0, 12)))
            .retrieve()
            .body(JsonNode.class);
    byte[] hash =
        MessageDigest.getInstance("SHA-256")
            .digest(issued.path("token").asString().getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    ids.add(devices.idFor(hash).toString());
    return issued;
  }

  @AfterEach
  void cleanup() {
    try (var fixture = devices) {
      for (String id : ids)
        jdbc.update("delete from winter_entries where device=uuid_to_bin(?)", id);
    }
  }

  @Test
  void requiresAuthenticationForReadingAndWriting() throws Exception {
    error(
        contracts
            .capture(
                "showcase-cards-anonymous",
                () -> anonymous.get().uri(PATH).retrieve().toEntity(JsonNode.class))
            .value(),
        401,
        "unauthorized");
    error(
        contracts
            .capture(
                "showcase-cards-unknown",
                () ->
                    anonymous
                        .put()
                        .uri(PATH)
                        .headers(h -> h.setBearerAuth(UUID.randomUUID().toString()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(change("join", 1))
                        .retrieve()
                        .toEntity(JsonNode.class))
            .value(),
        401,
        "unauthorized");
  }

  @Test
  void requestBudgetsIncludeAuthenticationAndFlush() throws Exception {
    empty(ok(contracts.capture("showcase-cards-empty", this::get).value()));
    error(
        contracts.capture("showcase-cards-inactive", () -> put(change("sync", 15))).value(),
        400,
        "not_participating");
    score(
        ok(contracts.capture("showcase-cards-join", () -> put(change("join", 5))).value()),
        5,
        false);
    score(
        ok(contracts.capture("showcase-cards-sync", () -> put(change("sync", 50))).value()),
        50,
        false);
    score(ok(contracts.capture("showcase-cards-get", this::get).value()), 50, false);
    clock.set(DEADLINE);
    error(
        contracts.capture("showcase-cards-closed", () -> put(change("join", 5))).value(),
        400,
        "winter_closed");
    var left = ok(contracts.capture("showcase-cards-leave", () -> put(LEAVE)).value());
    assertThat(left.path("participating").asBoolean()).isFalse();
  }

  @Test
  void privateDeviceCanJoinWithoutPublishing() {
    empty(ok(get()));
    var first = ok(put(change("join", 0)));
    score(first, 0, false);
    assertThat(first.path("winter").path("participants").asInt()).isOne();
    assertThat(first.path("winter").has("topPercent")).isFalse();
    var joined = ok(put(change("join", 50)));
    score(joined, 50, false);
    assertThat(joined).isEqualTo(ok(get()));
    var person = anonymous.get().uri("/people/{mark}", mark).retrieve().body(JsonNode.class);
    assertThat(person.path("mark").asString()).isEqualTo(mark);
    assertThat(person.path("cards").isMissingNode()).isTrue();
    assertThat(person.path("record").isNull() || person.path("record").isMissingNode()).isTrue();
  }

  @Test
  void acceptsOfflineCorrectionsUntilTheExactDeadlineThenOnlyLeave() {
    clock.set(START.minusNanos(1));
    error(put(change("join", 1)), 400, "winter_closed");
    empty(ok(get()));
    clock.set(START);
    score(ok(put(change("join", 4))), 4, false);
    for (int n : List.of(5, 15, 30, 50, 10000)) score(ok(put(change("sync", n))), n, false);
    clock.set(END.minusNanos(1));
    score(ok(put(change("sync", 30))), 30, false);
    clock.set(END);
    score(ok(put(change("sync", 15))), 15, false);
    clock.set(DEADLINE.minusNanos(1));
    score(ok(put(change("sync", 5))), 5, false);
    clock.set(DEADLINE);
    error(put(change("sync", 50)), 400, "winter_closed");
    error(put(change("join", 15)), 400, "winter_closed");
    score(ok(get()), 5, true);
    var left = ok(put(LEAVE));
    assertThat(left.path("participating").asBoolean()).isFalse();
    assertThat(left.path("winter").path("count").asInt()).isEqualTo(5);
    assertThat(left.path("winter").path("final").asBoolean()).isTrue();
    assertThat(ok(put(LEAVE))).isEqualTo(left);
    error(put(change("join", 0)), 400, "winter_closed");
    assertThat(ok(get())).isEqualTo(left);
  }

  @Test
  void syncCannotJoinOrUndoLeave() {
    error(put(change("sync", 15)), 400, "not_participating");
    empty(ok(put(LEAVE)));
    clock.set(END);
    score(ok(put(change("join", 15))), 15, false);
    var left = ok(put(LEAVE));
    assertThat(left.path("participating").asBoolean()).isFalse();
    error(put(change("sync", 30)), 400, "not_participating");
    assertThat(ok(get())).isEqualTo(left);
    score(ok(put(change("join", 5))), 5, false);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "[]",
        "null",
        "{\"action\":\"join\"}",
        "{\"action\":\"publish\",\"count\":5}",
        "{\"action\":\"feature\"}",
        "{\"action\":\"hide\"}",
        "{\"action\":\"leave\",\"count\":1}",
        "{\"action\":\"sync\",\"count\":-1}",
        "{\"action\":\"join\",\"count\":10001}",
        "{\"action\":\"sync\",\"count\":4.5}",
        "{\"action\":\"join\",\"count\":\"5\"}",
        "{\"action\":\"join\",\"count\":4294967301}",
        "{\"action\":\"sync\",\"count\":null}",
        "{\"action\":\"join\",\"count\":50,\"winterPublic\":true}"
      })
  void rejectsMalformedOrUnsupportedChanges(String fields) {
    var before = ok(put(change("join", 5)));
    String body =
        fields.startsWith("{\"")
            ? fields.replace("{", "{\"eventId\":\"winter-2026\",\"version\":1,")
            : fields;
    assertThat(put(body).getStatusCode().value()).isEqualTo(400);
    assertThat(ok(get())).isEqualTo(before);
  }

  @Test
  void rejectsWrongEventAndVersionEvenForLeave() {
    var before = ok(put(change("join", 15)));
    for (String body :
        List.of(
            LEAVE.replace("2026", "2027"),
            LEAVE.replace("1", "2"),
            LEAVE.replace("1", "1.0"),
            LEAVE.replace("1", "\"1\""),
            LEAVE.replace("1", "4294967297"))) {
      error(put(body), 400, "winter_event");
    }
    assertThat(ok(get())).isEqualTo(before);
  }

  @Test
  void tiesOnlyCountStrictlyHigherParticipantsOfTheSameWinter() throws Exception {
    for (int i = 0; i < 98; i++) seed(i < 8 ? 30 : 15, 1, "winter-2026", true);
    seed(50, 2, "winter-2026", true);
    seed(50, 1, "winter-2027", true);
    seed(50, 1, "winter-2026", false);
    var small = ok(put(change("join", 15))).path("winter");
    assertThat(small.path("participants").asInt()).isEqualTo(99);
    assertThat(small.has("topPercent")).isFalse();
    seed(15, 1, "winter-2026", true);
    var ranked = ok(contracts.capture("showcase-cards-get", this::get).value()).path("winter");
    assertThat(ranked.path("participants").asInt()).isEqualTo(100);
    assertThat(ranked.path("topPercent").asInt()).isEqualTo(8);
    assertThat(ok(put(change("sync", 4))).path("winter").has("topPercent")).isFalse();
    assertThat(ok(put(change("sync", 5))).path("winter").path("topPercent").asInt()).isEqualTo(99);
    assertThat(ok(put(change("sync", 30))).path("winter").path("topPercent").asInt()).isOne();
    assertThat(ok(put(LEAVE)).path("winter").has("topPercent")).isFalse();
  }

  private void seed(int count, int version, String event, boolean joined) throws Exception {
    register();
    jdbc.update(
        """
        insert into winter_entries(device,event_id,version,stations,participating)
        values(uuid_to_bin(?),?,?,?,?)
        """,
        ids.getLast(),
        event,
        version,
        count,
        joined);
  }

  @Test
  void simultaneousFirstJoinsAreUniqueAndSyncCannotResurrectParticipation() throws Exception {
    for (var result : race(change("join", 5), change("join", 15))) {
      assertThat(ok(result).path("winter").path("participants").asInt()).isOne();
    }
    var results = race(LEAVE, change("sync", 30));
    assertThat(ok(results.getFirst()).path("participating").asBoolean()).isFalse();
    if (results.getLast().getStatusCode().value() == 200) {
      score(ok(results.getLast()), 30, false);
      assertThat(results.getFirst().getBody().path("winter").path("count").asInt()).isEqualTo(30);
    } else {
      error(results.getLast(), 400, "not_participating");
    }
    assertThat(ok(get())).isEqualTo(results.getFirst().getBody());
  }

  private List<ResponseEntity<JsonNode>> race(String first, String second) throws Exception {
    var start = new CyclicBarrier(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var one =
          executor.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return put(first);
              });
      var two =
          executor.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return put(second);
              });
      return List.of(one.get(20, TimeUnit.SECONDS), two.get(20, TimeUnit.SECONDS));
    }
  }

  private static void empty(JsonNode cards) {
    assertThat(cards.path("participating").toString()).isEqualTo("false");
    assertThat(cards.hasNonNull("winter")).isFalse();
  }

  private static void score(JsonNode cards, int count, boolean finalized) {
    assertThat(cards.path("participating").asBoolean()).isTrue();
    var winter = cards.path("winter");
    assertThat(winter.path("eventId").asString()).isEqualTo("winter-2026");
    assertThat(winter.path("version").asInt()).isOne();
    assertThat(winter.path("count").asInt()).isEqualTo(count);
    assertThat(winter.path("final").isBoolean()).isTrue();
    assertThat(winter.path("final").asBoolean()).isEqualTo(finalized);
  }

  private static JsonNode ok(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    var cards = response.getBody();
    assertThat(cards.path("stations").toString()).isEqualTo("[]");
    assertThat(cards.hasNonNull("featured")).isFalse();
    assertThat(cards.path("winterPublic").toString()).isEqualTo("false");
    return cards;
  }

  private static void error(ResponseEntity<JsonNode> response, int status, String code) {
    assertThat(response.getStatusCode().value()).isEqualTo(status);
    assertThat(response.getBody().path("error").asString()).isEqualTo(code);
  }

  private ResponseEntity<JsonNode> get() {
    return client.get().uri(PATH).retrieve().toEntity(JsonNode.class);
  }

  private static String change(String action, int count) {
    return """
        {"eventId":"winter-2026","version":1,"action":"%s","count":%d}
        """
        .formatted(action, count);
  }

  private ResponseEntity<JsonNode> put(String body) {
    return client
        .put()
        .uri(PATH)
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .retrieve()
        .toEntity(JsonNode.class);
  }
}
