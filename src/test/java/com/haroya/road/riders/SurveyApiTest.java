package com.haroya.road.riders;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.riders.api.Surveyors;
import com.haroya.road.storage.api.PhotoObjects;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@IntegrationTest
class SurveyApiTest {
  private static final Instant NOW = Instant.parse("2026-12-22T03:00:00Z");
  private static final String LINE = "8bc738b932", FROM = "s003565", TO = "s003667";
  private static final String RIDE =
      """
      {"line":"8bc738b932","date":"2026-12-21","day":"weekday","grade":"急行","gradeBasis":"rider",
       "stops":[{"station":"s003565","arrived":null,"departed":481,"stopped":true},
                {"station":"s003667","arrived":484,"departed":null,"stopped":true}]}
      """;
  @Autowired JdbcTemplate jdbc;
  @Autowired TestClock clock;
  @Autowired JsonMapper json;
  @Autowired QueryContracts contracts;
  @Autowired Surveyors surveyors;
  @Autowired PhotoObjects objects;
  @Autowired ApplicationContext context;
  private DeviceFixture devices;
  private RestClient client;
  private String token;
  private UUID device;

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(NOW);
    devices = new DeviceFixture(jdbc);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (req, res) -> {})
            .build();
    token = DeviceFixture.issue(jdbc, "surveyor").get("token").asString();
    var hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    device = devices.idFor(hash);
    jdbc.update("insert into open_lines values(?,?)", LINE, "2026-12-22");
  }

  @AfterEach
  void cleanup() {
    jdbc.update("delete from open_lines where line=?", LINE);
    jdbc.update("delete from survey_edits where line=?", LINE);
    devices.close();
  }

  private ResponseEntity<JsonNode> call(HttpMethod method, String path, Object body) {
    var request = client.method(method).uri(path).headers(h -> h.setBearerAuth(token));
    if (body != null) request.body(body);
    return request.retrieve().toEntity(JsonNode.class);
  }

  private int put(UUID id, JsonNode ride) {
    return call(HttpMethod.PUT, "/api/me/surveys/" + id, ride).getStatusCode().value();
  }

  private int delete(UUID id) {
    return call(HttpMethod.DELETE, "/api/me/surveys/" + id, null).getStatusCode().value();
  }

  private ObjectNode ride() {
    return json.readTree(RIDE).asObject();
  }

  private JsonNode timetable() {
    return call(HttpMethod.GET, "/api/observed/timetables?line=" + LINE + "&station=" + FROM, null)
        .getBody();
  }

  @Test
  void onlyAppointedAccountsCanSendAndTheAppCanTell() {
    var id = UUID.randomUUID();
    assertThat(call(HttpMethod.GET, "/api/me", null).getBody().has("surveyor")).isFalse();
    var refused = call(HttpMethod.PUT, "/api/me/surveys/" + id, ride());
    assertThat(refused.getStatusCode().value()).isEqualTo(403);
    assertThat(refused.getBody().path("error").asString()).isEqualTo("surveyor");
    assertThat(delete(id)).isEqualTo(403);
    assertThat(
            client
                .put()
                .uri("/api/me/surveys/" + id)
                .body(ride())
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(401);
    assertThat(surveyors.appoint(device)).isTrue();
    assertThat(surveyors.appoint(device)).isFalse();
    assertThat(call(HttpMethod.GET, "/api/me", null).getBody().path("surveyor").asBoolean())
        .isTrue();
    assertThat(put(id, ride())).isEqualTo(204);
    assertThat(surveyors.dismiss(device)).isTrue();
    assertThat(surveyors.dismiss(device)).isFalse();
    assertThat(put(id, ride())).isEqualTo(403);
    assertThat(timetable().path("surveyed").size()).isOne();
  }

  @Test
  void oneRideShowsAtOnceApartFromAnonymousTimesAndCanBeCorrectedOrRemoved() throws Exception {
    surveyors.appoint(device);
    var id = UUID.randomUUID();
    assertThat(contracts.capture("survey-put", () -> put(id, ride())).value()).isEqualTo(204);
    var shown = timetable();
    assertThat(shown.path("directions").size()).isZero();
    assertThat(shown.path("surveyed").toString())
        .isEqualTo(
            "[{\"toward\":\"s003667\",\"day\":\"weekday\",\"departures\":[{\"minute\":481,\"days\":1,\"grade\":\"急行\",\"lastSeen\":\"2026-12\"}]}]");
    var corrected = ride();
    ((ObjectNode) corrected.at("/stops/0")).put("departed", 483);
    assertThat(put(id, corrected)).isEqualTo(204);
    assertThat(timetable().at("/surveyed/0/departures")).hasSize(1);
    assertThat(timetable().at("/surveyed/0/departures/0/minute").asInt()).isEqualTo(483);
    assertThat(contracts.capture("survey-delete", () -> delete(id)).value()).isEqualTo(204);
    assertThat(delete(id)).isEqualTo(204);
    assertThat(timetable().path("surveyed").size()).isZero();
  }

  private ResponseEntity<String> open(String path) {
    return client.get().uri("/api/open/timetables" + path).retrieve().toEntity(String.class);
  }

  @Test
  void aClosedLineShowsNothingToAnyone() {
    jdbc.update("delete from open_lines where line=?", LINE);
    surveyors.appoint(device);
    assertThat(put(UUID.randomUUID(), ride())).isEqualTo(204);
    assertThat(timetable().path("surveyed").size()).isZero();
    assertThat(open("").getBody()).contains("公開している路線はまだありません").doesNotContain("新宿線");
    assertThat(open("?line=" + LINE).getBody()).doesNotContain("篠崎");
    assertThat(open(".csv").getBody().lines()).hasSize(1);
  }

  @Test
  void anOpenLineIsPublishedWithoutDatesAccountsOrAnonymousTimes() throws Exception {
    surveyors.appoint(device);
    assertThat(put(UUID.randomUUID(), ride())).isEqualTo(204);
    var late = ride().put("grade", "a,\"b");
    at(late, 1452);
    assertThat(put(UUID.randomUUID(), late)).isEqualTo(204);
    jdbc.update(
        "insert into observed_minutes values(?,?,'weekday',?,'2026-12-01',700,'','',3)",
        LINE,
        FROM,
        TO);
    jdbc.update("insert into survey_edits values(?,?,?,'weekday',481,?,483)", LINE, FROM, TO, "急行");
    try {
      var file = contracts.capture("open-timetables", () -> open(".csv")).value();
      assertThat(file.getHeaders().getCacheControl()).contains("max-age=600");
      assertThat(file.getHeaders().getContentDisposition().getFilename())
          .isEqualTo("timetables.csv");
      assertThat(file.getBody().lines())
          .containsExactly(
              "operator,line,line_id,station,station_id,next_station,next_station_id,day,departure,type,observed_days,source",
              "都営,新宿線,8bc738b932,篠崎,s003565,瑞江,s003667,weekday,08:03,急行,1,operator",
              "都営,新宿線,8bc738b932,篠崎,s003565,瑞江,s003667,weekday,24:12,\"a,\"\"b\",1,operator");
      assertThat(open(".csv?line=unknown").getBody().lines()).hasSize(1);
      assertThat(open("").getBody()).contains("新宿線", "/timetables?line=8bc738b932", "ODbL");
      assertThat(open("?line=" + LINE).getBody())
          .contains("篠崎 → 瑞江", "平日", "8時", "<b>03</b>", "急行", "翌0時", "運営者の記録")
          .doesNotContain("2026-12", "11時", "利用者の記録");
      var shown = contracts.capture("open-timetable", this::timetable).value();
      assertThat(shown.at("/surveyed/0/departures/0/minute").asInt()).isEqualTo(483);
    } finally {
      jdbc.update("delete from observed_minutes where line=?", LINE);
    }
  }

  @Test
  void anotherAccountCannotTouchTheSameRideId() throws Exception {
    surveyors.appoint(device);
    var id = UUID.randomUUID();
    assertThat(put(id, ride())).isEqualTo(204);
    token = DeviceFixture.issue(jdbc, "other").get("token").asString();
    var hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    surveyors.appoint(devices.idFor(hash));
    assertThat(delete(id)).isEqualTo(204);
    assertThat(timetable().path("surveyed").size()).isOne();
  }

  @Test
  void otherDaysJoinTheSameTrainButTheSameDayAndOtherGradesDoNot() {
    surveyors.appoint(device);
    var rides =
        List.<Consumer<ObjectNode>>of(
            r -> {},
            r -> at(r.put("date", "2026-12-18"), 483),
            r -> at(r, 482),
            r -> at(r.put("date", "2026-12-17").put("grade", "各停"), 481),
            r -> at(r.put("date", "2026-12-19").put("day", "saturday"), 1452));
    for (var change : rides) {
      var ride = ride();
      change.accept(ride);
      assertThat(put(UUID.randomUUID(), ride)).isEqualTo(204);
    }
    var surveyed = timetable().path("surveyed");
    assertThat(surveyed.at("/0/day").asString()).isEqualTo("saturday");
    assertThat(surveyed.at("/0/departures/0/minute").asInt()).isEqualTo(1452);
    var weekday = new ArrayList<String>();
    for (var row : surveyed.at("/1/departures"))
      weekday.add(
          row.path("minute").asInt()
              + " "
              + row.path("days").asInt()
              + " "
              + row.path("grade").asString());
    assertThat(weekday).containsExactlyInAnyOrder("481 2 急行", "481 1 各停", "482 1 急行");
  }

  private static void at(ObjectNode ride, int departed) {
    ((ObjectNode) ride.at("/stops/0")).put("departed", departed);
    ((ObjectNode) ride.at("/stops/1")).put("arrived", departed + 3);
  }

  @Test
  void ridesWithAnUndecidedTimetableAreKeptButNotShownUntilDecided() {
    surveyors.appoint(device);
    var id = UUID.randomUUID();
    assertThat(put(id, ride().putNull("day"))).isEqualTo(204);
    assertThat(timetable().path("surveyed").size()).isZero();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from survey_rides where day_kind is null and device=uuid_to_bin(?)",
                Integer.class,
                device.toString()))
        .isOne();
    assertThat(put(id, ride().put("day", "holiday"))).isEqualTo(204);
    assertThat(timetable().at("/surveyed/0/day").asString()).isEqualTo("holiday");
  }

  @Test
  void oldRidesMayLeaveMiddleStopsUnknown() {
    surveyors.appoint(device);
    var ride = ride().put("date", "2025-11-17");
    ride.remove("grade");
    ride.remove("gradeBasis");
    ((ObjectNode) ride.at("/stops/1")).putNull("stopped").putNull("arrived");
    assertThat(put(UUID.randomUUID(), ride)).isEqualTo(204);
    var departure = timetable().at("/surveyed/0/departures/0");
    assertThat(departure.path("minute").asInt()).isEqualTo(481);
    assertThat(departure.path("grade").isNull()).isTrue();
    assertThat(departure.path("lastSeen").asString()).isEqualTo("2025-11");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from survey_stops where stopped is null and device=uuid_to_bin(?)",
                Integer.class,
                device.toString()))
        .isOne();
  }

  @Test
  void aRecordingGoesStraightToPrivateStorageWithTheDeclaredSize() throws Exception {
    byte[] file = {1, 2, 3, 4};
    var body = Map.of("kind", "field", "bytes", file.length);
    assertThat(call(HttpMethod.POST, "/api/me/recordings", body).getStatusCode().value())
        .isEqualTo(403);
    surveyors.appoint(device);
    var upload =
        contracts
            .capture("recording-open", () -> call(HttpMethod.POST, "/api/me/recordings", body))
            .value();
    assertThat(upload.getHeaders().getCacheControl()).isEqualTo("no-store");
    String name = upload.getBody().path("name").asString();
    assertThat(name).matches("20261222-120000-[a-f0-9-]{36}[.]field");
    var url = URI.create(upload.getBody().path("url").asString());
    assertThat(url.getQuery()).contains("X-Amz-Expires=900", "content-length");
    try (var http = HttpClient.newHttpClient()) {
      var stored =
          http.send(
              HttpRequest.newBuilder(url)
                  .header("Content-Type", upload.getBody().path("contentType").asString())
                  .PUT(HttpRequest.BodyPublishers.ofByteArray(file))
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(stored.statusCode()).as(stored.body()).isEqualTo(200);
    }
    assertThat(objects.get("recordings/" + name)).hasValue(file);
    objects.delete("recordings/" + name);
    for (var wrong :
        List.of(
            Map.of("kind", "photo", "bytes", 4),
            Map.of("kind", "field"),
            Map.of("kind", "field", "bytes", 0),
            Map.of("kind", "field", "bytes", 40_000_001)))
      assertThat(call(HttpMethod.POST, "/api/me/recordings", wrong).getStatusCode().value())
          .isEqualTo(400);
  }

  @Test
  void anyRiderWithAnAppPassSendsReportsUntilTheDayIsFull() throws Exception {
    var body = Map.of("kind", "report", "bytes", 4);
    assertThat(report(body, null).getStatusCode().value()).isEqualTo(401);
    String pass = pass();
    var upload = contracts.capture("report-open", () -> report(body, pass)).value();
    assertThat(upload.getBody().path("name").asString()).endsWith(".report");
    assertThat(URI.create(upload.getBody().path("url").asString()).getPath())
        .contains("recordings/" + upload.getBody().path("name").asString());
    assertThat(report(Map.of("kind", "photo", "bytes", 4), pass).getStatusCode().value())
        .isEqualTo(400);
    var full = Map.of("kind", "field", "bytes", 40_000_000);
    for (int i = 0; i < 49; i++)
      assertThat(report(full, pass).getStatusCode().value()).isEqualTo(200);
    var refused = report(full, pass);
    assertThat(refused.getStatusCode().value()).isEqualTo(429);
    assertThat(refused.getBody().path("error").asString()).isEqualTo("report_limit");
    clock.set(NOW.plus(1, ChronoUnit.DAYS));
    assertThat(report(full, pass()).getStatusCode().value()).isEqualTo(200);
  }

  private String pass() {
    Object issued = ReflectionTestUtils.invokeMethod(context.getBean("feedPasses"), "issue");
    return ReflectionTestUtils.invokeMethod(issued, "pass");
  }

  private ResponseEntity<JsonNode> report(Object body, String pass) {
    var request = client.post().uri("/api/reports");
    if (pass != null) request.header("X-Feed-Pass", pass);
    return request.body(body).retrieve().toEntity(JsonNode.class);
  }

  @Test
  void acceptsTwoHundredStopsAndRejectsOneMore() {
    surveyors.appoint(device);
    var ride = ride();
    var stops = ride.putArray("stops");
    for (int i = 0; i < 200; i++)
      stops.addObject().put("station", i % 2 == 0 ? FROM : TO).put("stopped", true);
    var id = UUID.randomUUID();
    assertThat(put(id, ride)).isEqualTo(204);

    stops.addObject().put("station", FROM).put("stopped", true);
    var response = call(HttpMethod.PUT, "/api/me/surveys/" + id, ride);
    assertThat(response.getStatusCode().value()).isEqualTo(400);
    assertThat(response.getBody().path("error").asString()).isEqualTo("survey");
  }

  @Test
  void rejectsRidesThatCannotHaveHappened() {
    surveyors.appoint(device);
    var wrong =
        List.<Consumer<ObjectNode>>of(
            r -> r.put("line", "unknown"),
            r -> r.remove("line"),
            r -> r.put("date", "2026-12-23"),
            r -> r.put("date", "2025-11-16"),
            r -> r.put("date", "today"),
            r -> r.put("day", "monday"),
            r -> r.remove("gradeBasis"),
            r -> r.remove("stops"),
            r -> r.withArray("stops").remove(1),
            r -> ((ObjectNode) r.at("/stops/1")).put("station", FROM),
            r -> ((ObjectNode) r.at("/stops/1")).put("station", "s000001"),
            r -> ((ObjectNode) r.at("/stops/1")).put("arrived", 480),
            r -> ((ObjectNode) r.at("/stops/1")).put("arrived", 1620),
            r -> ((ObjectNode) r.at("/stops/0")).put("departed", 179),
            r -> ((ObjectNode) r.at("/stops/0")).put("stopped", false));
    for (var change : wrong) {
      var ride = ride();
      change.accept(ride);
      var response = call(HttpMethod.PUT, "/api/me/surveys/" + UUID.randomUUID(), ride);
      assertThat(response.getStatusCode().value()).as(ride.toString()).isEqualTo(400);
      assertThat(response.getBody().path("error").asString()).isEqualTo("survey");
    }
    assertThat(timetable().path("surveyed").size()).isZero();
  }
}
