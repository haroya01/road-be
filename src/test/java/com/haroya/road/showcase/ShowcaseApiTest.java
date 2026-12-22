package com.haroya.road.showcase;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.record.api.RecordWithdrawn;
import com.haroya.road.showcase.api.PublicCards;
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
import java.util.concurrent.Callable;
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
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@IntegrationTest
class ShowcaseApiTest {
  private static final String PATH = "/me/cards";
  private static final String LEAVE =
      """
      {"action":"leave","eventId":"winter-2026","version":1}
      """;
  private static final String PUBLISH =
      """
      {"action":"publish","eventId":"winter-2026","version":1,"key":"winter-2026","count":5}
      """;
  private static final String FEATURE =
      """
      {"action":"feature","eventId":"winter-2026","version":1,"key":"winter-2026"}
      """;
  private static final String HIDE = FEATURE.replace("feature", "hide");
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
    var issued = DeviceFixture.issue(jdbc, UUID.randomUUID().toString().substring(0, 12));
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
      withdraw();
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
  void coverOnlyContainsThePublishedWinter(
      @Autowired PublicCards cards, @Autowired ObjectMapper mapper) throws Exception {
    var owner = UUID.fromString(ids.getFirst());
    assertThat(cards.forDevice(owner)).isEmpty();
    shareRecord();
    ok(put(change("join", 5)));
    assertThat(contracts.capture("showcase-cover-hidden", () -> cards.forDevice(owner)).value())
        .isEmpty();
    visible(contracts.capture("showcase-cards-publish", () -> put(PUBLISH)).value(), false);
    assertThat(cards.forDevice(owner).orElseThrow().featured()).isNull();
    var pinned =
        visible(contracts.capture("showcase-cards-feature", () -> put(FEATURE)).value(), true);
    var cover =
        contracts
            .capture("showcase-cover-visible", () -> cards.forDevice(owner))
            .value()
            .orElseThrow();
    var json = mapper.readTree(mapper.writeValueAsBytes(cover));
    assertThat(json.path("stations").toString()).isEqualTo("[]");
    assertThat(json.path("featured").asString()).isEqualTo("winter-2026");
    assertThat(json.path("winter")).isEqualTo(pinned.path("winter"));
    ok(contracts.capture("showcase-cards-hide", () -> put(HIDE)).value());
    assertThat(cards.forDevice(owner)).isEmpty();
  }

  @Test
  void withdrawalRunsInTheRecordTransaction(
      @Autowired TransactionTemplate tx,
      @Autowired ApplicationEventPublisher events,
      @Autowired PublicCards cards) {
    var owner = UUID.fromString(ids.getFirst());
    shareRecord();
    ok(put(change("join", 5)));
    visible(put(PUBLISH), false);
    visible(put(FEATURE), true);
    tx.executeWithoutResult(
        status -> {
          events.publishEvent(new RecordWithdrawn(owner));
          assertThat(cards.forDevice(owner)).isEmpty();
          status.setRollbackOnly();
        });
    assertThat(cards.forDevice(owner).orElseThrow().featured()).isEqualTo("winter-2026");
  }

  @Test
  void publishingRequiresPublicRecordsAndMatchingEligibleParticipation() throws Exception {
    empty(ok(put(HIDE)));
    error(
        contracts.capture("showcase-cards-private", () -> put(PUBLISH)).value(),
        403,
        "record_private");
    shareRecord();
    error(put(PUBLISH), 400, "not_participating");
    ok(put(change("join", 4)));
    error(put(PUBLISH.replace("5", "4")), 400, "winter_count");
    ok(put(change("sync", 5)));
    error(put(PUBLISH.replace("5", "15")), 400, "winter_count");
    error(put(FEATURE), 400, "card_action");
    ok(get());
    var shown = visible(put(PUBLISH), false);
    score(shown, 5, false);
    assertThat(visible(get(), false)).isEqualTo(shown);
    var pinned = visible(put(FEATURE), true);
    assertThat(visible(put(FEATURE), true)).isEqualTo(pinned);
    assertThat(visible(put(PUBLISH), true)).isEqualTo(pinned);
  }

  @Test
  void changesAreScopedToTheAuthenticatedDevice() throws Exception {
    shareRecord();
    ok(put(change("join", 5)));
    var shown = visible(put(PUBLISH), false);
    var other = register();
    var stranger =
        anonymous
            .mutate()
            .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + other.path("token").asString())
            .build();
    empty(ok(put(stranger, HIDE)));
    error(put(stranger, FEATURE), 403, "record_private");
    assertThat(visible(get(), false)).isEqualTo(shown);
  }

  @Test
  void deadlineFreezesTheCountButStillAllowsVisibilityChanges() {
    shareRecord();
    ok(put(change("join", 5)));
    visible(put(PUBLISH), false);
    visible(put(FEATURE), true);
    clock.set(DEADLINE);
    score(visible(get(), true), 5, true);
    score(ok(put(HIDE)), 5, true);
    score(ok(put(HIDE)), 5, true);
    error(put(FEATURE), 400, "card_action");
    score(visible(put(PUBLISH), false), 5, true);
    score(visible(put(FEATURE), true), 5, true);
  }

  @ParameterizedTest
  @ValueSource(strings = {"join", "sync"})
  void changingTheDisplayedCountRequiresNewConsent(String action) throws Exception {
    shareRecord();
    ok(put(change("join", 5)));
    visible(put(PUBLISH), false);
    visible(put(FEATURE), true);
    visible(put(change(action, 5)), true);
    score(
        ok(
            contracts
                .capture("showcase-cards-correct-" + action, () -> put(change(action, 15)))
                .value()),
        15,
        false);
    score(ok(put(change(action, 5))), action.equals("sync") ? 15 : 5, false);
    if (action.equals("sync")) {
      error(put(PUBLISH), 400, "winter_count");
      score(ok(put(change("join", 5))), 5, false);
    }
    visible(put(PUBLISH), false);
    visible(put(FEATURE), true);
    assertThat(ok(put(LEAVE)).path("participating").asBoolean()).isFalse();
    error(put(PUBLISH), 400, "not_participating");
    score(ok(put(change("join", 5))), 5, false);
  }

  @Test
  void lowerSyncPreservesCountAndFeaturedCard() throws Exception {
    shareRecord();
    ok(put(change("join", 5)));
    visible(put(PUBLISH), false);
    var pinned = visible(put(FEATURE), true);
    for (int count : List.of(4, 0))
      assertThat(visible(put(change("sync", count)), true)).isEqualTo(pinned);
    for (var result : race(change("sync", 0), change("sync", 5)))
      assertThat(visible(result, true)).isEqualTo(pinned);
    score(ok(put(HIDE)), 5, false);
    assertThat(ok(put(LEAVE)).path("participating").asBoolean()).isFalse();
  }

  @Test
  void invalidCardKeysVersionsAndFieldsCannotChangeVisibility() {
    shareRecord();
    ok(put(change("join", 5)));
    visible(put(PUBLISH), false);
    var pinned = visible(put(FEATURE), true);
    for (String body :
        List.of(
            HIDE.replace("1", "2"),
            HIDE.replace("2026", "2027"),
            HIDE.replace("key", "mark"),
            HIDE.replace("\"key\":\"winter-2026\"", "\"key\":\"station:1\""),
            HIDE.replace("}", ",\"count\":5}"),
            FEATURE.replace("}", ",\"count\":5}"),
            PUBLISH.replace(",\"count\":5", ""),
            PUBLISH.replace("5", "5.0"),
            PUBLISH.replace("key", "device"),
            PUBLISH.replace("}", ",\"mark\":\"" + mark + "\"}"))) {
      assertThat(put(body).getStatusCode().value()).isEqualTo(400);
    }
    assertThat(visible(get(), true)).isEqualTo(pinned);
  }

  @Test
  void withdrawalClearsEveryVersionWithoutLeavingOrRestoringOnReshare(
      @Autowired PublicCards cards) {
    shareRecord();
    ok(put(change("join", 5)));
    visible(put(PUBLISH), false);
    visible(put(FEATURE), true);
    jdbc.update(
        """
      insert into winter_entries(device,event_id,version,stations,participating,winter_public,featured)
      values(uuid_to_bin(?),'winter-2026',2,30,true,true,true)
      """,
        ids.getFirst());
    ok(put(HIDE));
    assertThat(cards.forDevice(UUID.fromString(ids.getFirst()))).isEmpty();
    visible(put(PUBLISH), false);
    visible(put(FEATURE), true);
    assertThat(withdraw().getStatusCode().value()).isEqualTo(204);
    assertThat(cards.forDevice(UUID.fromString(ids.getFirst()))).isEmpty();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from winter_entries where device=uuid_to_bin(?) and (winter_public or featured)",
                Integer.class,
                ids.getFirst()))
        .isZero();
    error(put(FEATURE), 403, "record_private");
    score(ok(put(HIDE)), 5, false);
    shareRecord();
    score(ok(get()), 5, false);
    error(put(FEATURE), 400, "card_action");
  }

  @ParameterizedTest
  @ValueSource(strings = {"publish", "feature"})
  void withdrawalRacingWithVisibilityChangesAlwaysHidesTheEntry(String action) throws Exception {
    shareRecord();
    ok(put(change("join", 5)));
    if (action.equals("feature")) visible(put(PUBLISH), false);
    var result = race(() -> put(action.equals("feature") ? FEATURE : PUBLISH), this::withdraw);
    assertThat(result.getLast().getStatusCode().value()).isEqualTo(204);
    if (result.getFirst().getStatusCode().value() == 200)
      visible(result.getFirst(), action.equals("feature"));
    else error(result.getFirst(), 403, "record_private");
    score(ok(get()), 5, false);
  }

  private void shareRecord() {
    assertThat(
            client
                .put()
                .uri("/me/record")
                .body(Map.of("ridden", List.of(), "visited", List.of()))
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(200);
  }

  private ResponseEntity<JsonNode> withdraw() {
    return client.delete().uri("/me/record").retrieve().toEntity(JsonNode.class);
  }

  private static JsonNode visible(ResponseEntity<JsonNode> response, boolean featured) {
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    var cards = response.getBody();
    assertThat(cards.path("stations").toString()).isEqualTo("[]");
    assertThat(cards.path("winterPublic").toString()).isEqualTo("true");
    if (featured) assertThat(cards.path("featured").asString()).isEqualTo("winter-2026");
    else assertThat(cards.hasNonNull("featured")).isFalse();
    return cards;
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
  void keepsHighestSyncUntilTheExactDeadlineThenOnlyLeave() {
    clock.set(START.minusNanos(1));
    error(put(change("join", 1)), 400, "winter_closed");
    empty(ok(get()));
    clock.set(START);
    score(ok(put(change("join", 4))), 4, false);
    for (int n : List.of(5, 15, 30, 50, 10000)) score(ok(put(change("sync", n))), n, false);
    clock.set(END.minusNanos(1));
    score(ok(put(change("sync", 30))), 10000, false);
    clock.set(END);
    score(ok(put(change("sync", 15))), 10000, false);
    clock.set(DEADLINE.minusNanos(1));
    score(ok(put(change("sync", 5))), 10000, false);
    clock.set(DEADLINE);
    error(put(change("sync", 50)), 400, "winter_closed");
    error(put(change("join", 15)), 400, "winter_closed");
    score(ok(get()), 10000, true);
    var left = ok(put(LEAVE));
    assertThat(left.path("participating").asBoolean()).isFalse();
    assertThat(left.path("winter").path("count").asInt()).isEqualTo(10000);
    assertThat(left.path("winter").path("final").asBoolean()).isTrue();
    assertThat(ok(put(LEAVE))).isEqualTo(left);
    error(put(change("join", 0)), 400, "winter_closed");
    assertThat(ok(get())).isEqualTo(left);
  }

  @Test
  void syncCannotJoinOrUndoLeave() {
    error(put(change("sync", 15)), 400, "not_participating");
    assertThat(ok(put(LEAVE)).path("participating").asBoolean()).isFalse();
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
    assertThat(ok(put(change("join", 4))).path("winter").has("topPercent")).isFalse();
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
    return race(() -> put(first), () -> put(second));
  }

  private List<ResponseEntity<JsonNode>> race(
      Callable<ResponseEntity<JsonNode>> first, Callable<ResponseEntity<JsonNode>> second)
      throws Exception {
    var start = new CyclicBarrier(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var one =
          executor.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return first.call();
              });
      var two =
          executor.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return second.call();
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
    return put(client, body);
  }

  private static ResponseEntity<JsonNode> put(RestClient requester, String body) {
    return requester
        .put()
        .uri(PATH)
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .retrieve()
        .toEntity(JsonNode.class);
  }
}
