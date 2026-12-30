package com.haroya.road.flag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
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
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class FlagSyncTest {
  private static final Instant NOW = Instant.parse("2026-12-31T15:00:00Z");
  private static final long DAY = LocalDate.of(2027, 1, 1).toEpochDay();
  private static final String HOME = "s005093";
  private static final String FAR = "s000375";
  private static final long TIME = NOW.toEpochMilli();
  @Autowired TestClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired JsonMapper json;
  @Autowired QueryContracts contracts;
  @Autowired FlagRepository flags;
  @MockitoSpyBean FlagDayRepository days;
  @MockitoSpyBean FlagOpenings openings;
  private DeviceFixture devices;
  private RestClient client;
  private final List<User> users = new ArrayList<>();
  private User reader;
  private User writer;

  private record User(UUID id, String mark, String token) {}

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(NOW);
    devices = new DeviceFixture(jdbc);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    writer = register("writer");
    reader = register("reader");
  }

  private User register(String name) throws Exception {
    var response = DeviceFixture.issue(jdbc, name);
    String token = response.get("token").asString();
    var hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    var user = new User(devices.idFor(hash), response.get("mark").asString(), token);
    users.add(user);
    return user;
  }

  @AfterEach
  void cleanup() {
    for (var user : users) {
      jdbc.update("delete from flag_receipts where viewer=uuid_to_bin(?)", user.id.toString());
      jdbc.update("delete from flag_days where viewer=uuid_to_bin(?)", user.id.toString());
    }
    for (var user : users) {
      jdbc.update(
          "delete from flag_photos where flag in (select id from people_flags where author=uuid_to_bin(?))",
          user.id.toString());
      jdbc.update("delete from people_flags where author=uuid_to_bin(?)", user.id.toString());
    }
    devices.close();
  }

  private long plant(String station) {
    var flag =
        new PeopleFlag(
            writer.id, UUID.randomUUID(), station, "title", "body", null, NOW.minusSeconds(2));
    flags.insert(flag, null);
    return flag.id();
  }

  private static Alight event(String station, long time) {
    return new Alight(
        station,
        station.equals(FAR) ? "2c2c6d0fd1" : "1e5c54c3fe",
        UUID.randomUUID().toString(),
        time,
        true);
  }

  private ResponseEntity<JsonNode> send(User user, Object input) {
    var request = client.post().uri("/api/flags/sync").contentType(MediaType.APPLICATION_JSON);
    if (user != null) request.headers(h -> h.setBearerAuth(user.token));
    return request.body(input).retrieve().toEntity(JsonNode.class);
  }

  private JsonNode sync(User user, Alight... events) {
    return ok(send(user, List.of(events)));
  }

  private static JsonNode ok(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    return response.getBody();
  }

  @Test
  void requiresAuthenticationAndRejectsMalformedHistoriesBeforeAllocation() throws Exception {
    var valid = event(HOME, TIME);
    assertThat(send(null, List.of()).getStatusCode().value()).isEqualTo(401);
    assertThat(
            send(new User(null, null, UUID.randomUUID().toString()), List.of())
                .getStatusCode()
                .value())
        .isEqualTo(401);
    for (var body :
        List.of(
            Map.of(),
            "[null]",
            "[] []",
            "[{\"verified\":false,\"verified\":true}]",
            json.writeValueAsString(List.of(valid, valid)).replaceFirst("true", "1"),
            json.writeValueAsString(List.of(valid)).replace("true", "\"true\""))) {
      assertThat(send(reader, body).getStatusCode().value()).isEqualTo(400);
    }
    var rejected =
        contracts
            .capture("flag-sync-invalid", () -> send(reader, Collections.nCopies(101, valid)))
            .value();
    assertThat(rejected.getStatusCode().value()).isEqualTo(400);
    assertThat(rejected.getBody().path("error").asString()).isEqualTo("alight");
    assertThat(send(reader, " ".repeat(65536) + "[]").getStatusCode().value()).isEqualTo(413);
    assertThat(sync(reader)).isEqualTo(json.readTree("{\"planted\":[],\"received\":[]}"));
    plant(HOME);
    assertThat(sync(reader, valid).path("received").size()).isOne();
  }

  @Test
  void onlyAnAlightStrictlyAfterReceiptUnlocksSyncContent() {
    var alight = event(HOME, TIME);
    var planted =
        client
            .post()
            .uri("/api/flags")
            .headers(h -> h.setBearerAuth(writer.token))
            .body(
                Map.of(
                    "alight",
                    alight,
                    "requestId",
                    UUID.randomUUID(),
                    "title",
                    "title",
                    "body",
                    "body",
                    "photo",
                    jpeg()))
            .retrieve()
            .body(JsonNode.class);
    long id = planted.get("id").asLong();
    var legacy = planted.deepCopy();
    ((tools.jackson.databind.node.ObjectNode) legacy.get("content")).remove("stamped");
    assertThat(sync(writer).path("planted").get(0)).isEqualTo(legacy);
    var locked =
        json.readTree(
            """
      {"planted":[],"received":[{"id":%d,"station":"s005093","title":"title","expires":%d}]}
      """
                .formatted(id, DAY + 7));
    var stale = event("unknown", TIME);
    var wrong = new Alight(HOME, "wrong", alight.ride(), TIME + 1, true);
    assertThat(sync(reader, stale, wrong, event(HOME, TIME + 60001)).path("received").size())
        .isZero();
    assertThat(sync(reader, stale, event(HOME, TIME + 60000))).isEqualTo(locked);
    clock.set(NOW.plusMillis(1));
    assertThat(sync(reader, event(HOME, TIME - 1))).isEqualTo(locked);
    assertThat(sync(reader, alight)).isEqualTo(locked);
    assertThat(sync(reader, event("s005096", TIME + 1))).isEqualTo(locked);
    assertThat(photo(id)).isEqualTo(200);
    assertThat(sync(reader, wrong, stale)).isEqualTo(locked);
    var opened = sync(reader, stale, event(HOME, TIME + 1), alight);
    assertThat(opened)
        .isEqualTo(
            json.readTree(
                """
      {"planted":[],"received":[{"id":%d,"station":"s005093","title":"title","content":{"body":"body","nickname":"writer","hasPhoto":true}}]}
      """
                    .formatted(id)));
    assertThat(photo(id)).isEqualTo(200);
    assertThat(sync(reader, event(HOME, TIME + 1))).isEqualTo(opened);
    clock.set(NOW.plus(30, ChronoUnit.DAYS));
    assertThat(sync(reader)).isEqualTo(opened);
    assertThat(sync(writer).path("planted").get(0).path("openings"))
        .isEqualTo(json.valueToTree(List.of(Math.toIntExact(DAY))));
  }

  private static byte[] jpeg() {
    try (var out = new java.io.ByteArrayOutputStream()) {
      javax.imageio.ImageIO.write(
          new java.awt.image.BufferedImage(4, 4, java.awt.image.BufferedImage.TYPE_INT_RGB),
          "jpeg",
          out);
      return out.toByteArray();
    } catch (java.io.IOException e) {
      throw new AssertionError(e);
    }
  }

  private int photo(long id) {
    return client
        .get()
        .uri("/api/flags/{id}/photo", id)
        .headers(h -> h.setBearerAuth(reader.token))
        .retrieve()
        .toBodilessEntity()
        .getStatusCode()
        .value();
  }

  @ParameterizedTest
  @ValueSource(ints = {7, 30})
  void expiresAtTokyoMidnightEvenForAnEarlierAlight(int lifetime) {
    String station = lifetime == 7 ? HOME : FAR;
    plant(station);
    var locked = sync(reader, event(HOME, TIME));
    assertThat(locked.at("/received/0/expires").asLong()).isEqualTo(DAY + lifetime);
    var expiry = NOW.plus(lifetime, ChronoUnit.DAYS);
    clock.set(expiry.minusMillis(1));
    assertThat(sync(reader)).isEqualTo(locked);
    clock.set(expiry);
    assertThat(sync(reader, event(station, expiry.toEpochMilli() - 1)).path("received").size())
        .isZero();
    assertThat(sync(writer).at("/planted/0/openings").size()).isZero();
  }

  @Test
  void preservesDuplicateDatesButNeverIdentifiesReadersOrCountsRetries() throws Exception {
    long id = plant(HOME);
    var other = register("other");
    var last = register("last");
    for (var user : List.of(reader, other, last)) sync(user, event(HOME, TIME));
    clock.set(NOW.plusMillis(1));
    sync(reader, event(HOME, TIME + 1));
    clock.set(NOW.plus(1, ChronoUnit.DAYS));
    for (var user : List.of(reader, other, last)) sync(user, event(HOME, TIME + 1));
    assertThat(sync(writer))
        .isEqualTo(
            json.readTree(
                """
      {"received":[],"planted":[{"id":%d,"station":"s005093","title":"title","content":{"body":"body","nickname":"writer","hasPhoto":false},"openings":[%d,%d,%d]}]}
      """
                    .formatted(id, DAY + 1, DAY + 1, DAY)));
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 100})
  void fullDayAndReadOnlyBudgetsAreIndependentOfInputSize(int count) throws Exception {
    prepareFullDay();
    var history = new ArrayList<Alight>();
    if (count == 100) {
      for (var station :
          List.of(
              "s004997", "s005017", "s005035", "s005048", "s005055", "s005071", "s005080",
              "s005081", "s005086", "s005087")) {
        history.add(event(station, TIME + 100 - history.size()));
      }
      var stations = Station.load();
      for (var station : stations.keySet().stream().sorted().limit(89).toList()) {
        history.add(
            new Alight(
                station,
                stations.get(station).lines().iterator().next(),
                UUID.randomUUID().toString(),
                TIME + 100 - history.size(),
                true));
      }
      clock.set(NOW.plusMillis(100));
    }
    history.add(event(HOME, TIME));
    assertThat(history).hasSize(count);
    var shelf = ok(contracts.capture("flag-sync-full", () -> send(reader, history)).value());
    assertThat(shelf.path("received").size()).isEqualTo(4);
    assertThat(shelf.at("/received/3/content/nickname").asString()).isEqualTo("writer");
    assertThat(ok(contracts.capture("flag-sync-empty", () -> send(reader, List.of())).value()))
        .isEqualTo(shelf);
  }

  @Test
  void opensMultipleStationsInOneUpdateAndKeepsTheirDatesSeparate() {
    plant(HOME);
    plant(FAR);
    sync(reader, event(HOME, TIME));
    clock.set(NOW.plusMillis(1));
    var result = sync(reader, event(FAR, TIME + 1), event(HOME, TIME + 1));
    verify(openings).open(any(), anyLong(), any());
    assertThat(result.path("received").size()).isEqualTo(2);
    for (var item : result.path("received")) assertThat(item.has("content")).isTrue();
    var planted = sync(writer).path("planted");
    assertThat(planted.size()).isEqualTo(2);
    for (var item : planted) assertThat(item.path("openings").size()).isOne();
  }

  private void prepareFullDay() {
    plant(HOME);
    clock.set(NOW.minusMillis(1));
    sync(reader, event(HOME, TIME - 1));
    clock.set(NOW);
    plant("s005096");
    plant("s005099");
    plant(FAR);
  }

  @Test
  void retriesFirstInsertAfterAnotherRequestClaimedYesterday() throws Exception {
    prepareFullDay();
    doAnswer(
            call -> {
              call.callRealMethod();
              return null;
            })
        .doCallRealMethod()
        .when(days)
        .lastDay(reader.id);
    var shelf =
        ok(
            contracts
                .capture("flag-sync-retry", () -> send(reader, List.of(event(HOME, TIME))))
                .value());
    assertThat(shelf.path("received").size()).isEqualTo(4);
    assertThat(shelf.at("/received/3/content/body").asString()).isEqualTo("body");
  }

  @Test
  void firstDayAndSimultaneousOpeningsCommitOnlyOnce() throws Exception {
    plant(FAR);
    plant("s005096");
    plant(HOME);
    var barrier = new CyclicBarrier(2);
    doAnswer(
            call -> {
              barrier.await(10, TimeUnit.SECONDS);
              return call.callRealMethod();
            })
        .when(days)
        .insertDay(reader.id, DAY);
    race(TIME);
    verify(days, times(3)).lastDay(reader.id);
    clock.set(NOW.plusMillis(1));
    doAnswer(
            call -> {
              barrier.await(10, TimeUnit.SECONDS);
              return call.callRealMethod();
            })
        .when(openings)
        .open(any(), anyLong(), any());
    race(TIME + 1);
    assertThat(sync(writer).at("/planted/0/openings").size()).isOne();
  }

  private void race(long time) throws Exception {
    try (var pool = Executors.newFixedThreadPool(2)) {
      var a = pool.submit(() -> sync(reader, event(HOME, time)));
      var b = pool.submit(() -> sync(reader, event(HOME, time)));
      var first = a.get(20, TimeUnit.SECONDS);
      assertThat(b.get(20, TimeUnit.SECONDS)).isEqualTo(first);
      assertThat(first.path("received").size()).isEqualTo(3);
      for (var item : first.path("received"))
        assertThat(item.has("content"))
            .isEqualTo(time > TIME && item.path("station").asString().equals(HOME));
    }
  }

  @Test
  void failedOpeningRollsBackDistributionAndDay() {
    prepareFullDay();
    doAnswer(
            call -> {
              call.callRealMethod();
              throw ApiException.conflict("request_id");
            })
        .doCallRealMethod()
        .when(openings)
        .open(any(), anyLong(), any());
    assertThat(send(reader, List.of(event(HOME, TIME))).getStatusCode().value()).isEqualTo(409);
    var shelf = sync(reader);
    assertThat(shelf.path("received").size()).isOne();
    assertThat(shelf.at("/received/0").has("content")).isFalse();
    assertThat(sync(reader, event(HOME, TIME)).path("received").size()).isEqualTo(4);
  }

  @ParameterizedTest
  @ValueSource(strings = {"hide", "moderation", "expiry"})
  void changeBetweenSelectionAndUpdatePreventsOpening(String change) {
    long id = plant(HOME);
    sync(reader, event(HOME, TIME));
    clock.set(NOW.plusMillis(1));
    doAnswer(
            call -> {
              try (var worker = Executors.newSingleThreadExecutor()) {
                worker
                    .submit(
                        () -> {
                          switch (change) {
                            case "hide" -> hide(id);
                            case "moderation" ->
                                jdbc.update(
                                    "update people_flags set moderation_hidden=true where id=?",
                                    id);
                            case "expiry" ->
                                jdbc.update(
                                    "update flag_receipts set expires_day=? where flag=?", DAY, id);
                            default -> throw new AssertionError();
                          }
                        })
                    .get(10, TimeUnit.SECONDS);
              }
              return call.callRealMethod();
            })
        .when(openings)
        .open(any(), anyLong(), any());
    assertThat(sync(reader, event(HOME, TIME + 1)).path("received").size()).isZero();
    assertThat(
            jdbc.queryForObject(
                "select opened_day from flag_receipts where flag=?", Long.class, id))
        .isNull();
    if (change.equals("moderation")) assertThat(sync(writer).path("planted").size()).isZero();
  }

  private void hide(long id) {
    var response =
        client
            .post()
            .uri("/api/flags/{id}/hide", id)
            .headers(h -> h.setBearerAuth(reader.token))
            .body(Map.of("report", false, "note", ""))
            .retrieve()
            .toBodilessEntity();
    assertThat(response.getStatusCode().value()).isEqualTo(204);
  }

  private void block(boolean enabled) {
    var response =
        (enabled ? client.put() : client.delete())
            .uri("/api/people/{mark}/block", writer.mark)
            .headers(h -> h.setBearerAuth(reader.token))
            .retrieve()
            .toBodilessEntity();
    assertThat(response.getStatusCode().value()).isEqualTo(204);
  }

  @Test
  void rejectsBlockedOpeningsAndRechecksBlocksBeforeReturningNewContent() {
    long id = plant(HOME);
    sync(reader, event(HOME, TIME));
    clock.set(NOW.plusMillis(1));
    var visit = event(HOME, TIME + 1);
    try {
      block(true);
      assertThat(sync(reader, visit).path("received").size()).isZero();
      assertThat(sync(writer).at("/planted/0/openings").size()).isZero();
      block(false);
      doAnswer(
              call -> {
                var result = call.callRealMethod();
                block(true);
                return result;
              })
          .when(openings)
          .open(any(), anyLong(), any());
      assertThat(sync(reader, visit).path("received").size()).isZero();
    } finally {
      block(false);
    }
    assertThat(sync(reader).at("/received/0/content/body").asString()).isEqualTo("body");
    hide(id);
    assertThat(sync(reader).path("received").size()).isZero();
    assertThat(sync(writer).at("/planted/0/openings").size()).isOne();
  }

  @Test
  void notebookReadsDoNotCreateReceiptsAndOldClientsStillReceiveUnhiddenCards() throws Exception {
    var page =
        client
            .post()
            .uri("/api/flags/notebook")
            .headers(h -> h.setBearerAuth(writer.token))
            .body(
                Map.of(
                    "station",
                    HOME,
                    "requestId",
                    UUID.randomUUID(),
                    "title",
                    "title",
                    "body",
                    "body",
                    "at",
                    TIME))
            .retrieve()
            .body(JsonNode.class);
    var id = page.path("id").asLong();
    assertThat(
            client
                .get()
                .uri("/api/stations/{station}/notebook", HOME)
                .headers(h -> h.setBearerAuth(reader.token))
                .retrieve()
                .body(JsonNode.class)
                .at("/cards/0/id")
                .asLong())
        .isEqualTo(id);
    assertThat(sync(reader).path("received").size()).isZero();
    hide(id);
    assertThat(sync(reader, event(HOME, TIME)).path("received").size()).isZero();
    var other = register("other");
    assertThat(sync(other, event(HOME, TIME)).at("/received/0/id").asLong()).isEqualTo(id);
    clock.set(NOW.plusMillis(1));
    assertThat(sync(other, event(HOME, TIME + 1)).at("/received/0/content"))
        .isEqualTo(
            json.readTree(
                """
        {"body":"body","nickname":"writer","hasPhoto":false}
        """));
  }
}
