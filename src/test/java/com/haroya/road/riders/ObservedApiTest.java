package com.haroya.road.riders;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class ObservedApiTest {
  private static final Instant NOW = Instant.parse("2026-12-22T03:00:00Z");
  private static final String LINE = "8bc738b932", FROM = "s003565", TO = "s003667";
  @Autowired JdbcTemplate jdbc;
  @Autowired TestClock clock;
  @Autowired QueryContracts contracts;
  @Autowired Pieces pieces;
  private RestClient client;
  private int issued;

  @BeforeEach
  void setup(@LocalServerPort int port) {
    clock.set(NOW);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (req, res) -> {})
            .build();
  }

  @AfterEach
  void cleanup() {
    jdbc.update("delete from observed_tickets where expires_on>'2000-01-01'");
    jdbc.update("delete from observed_grants where granted>0");
    jdbc.update("delete from observed_times where seen>0");
    jdbc.update("delete from observed_runs where seen>0");
  }

  private String ticket(LocalDate expires) throws Exception {
    byte[] raw = new byte[32];
    raw[0] = (byte) ++issued;
    jdbc.update(
        "insert into observed_tickets values(?,?)",
        MessageDigest.getInstance("SHA-256").digest(raw),
        expires);
    return Base64.getEncoder().encodeToString(raw);
  }

  private String ticket() throws Exception {
    return ticket(LocalDate.of(2026, 12, 30));
  }

  private ResponseEntity<JsonNode> send(String path, String ticket, Map<String, Object> body) {
    var request = client.post().uri("/api/observed/" + path);
    if (ticket != null) request.header(ObservedController.TICKET, ticket);
    return request.body(body).retrieve().toEntity(JsonNode.class);
  }

  private static Map<String, Object> time() {
    return new HashMap<>(
        Map.of(
            "line",
            LINE,
            "station",
            FROM,
            "toward",
            TO,
            "departed",
            "2026-12-21T08:01+09:00",
            "day",
            "weekday"));
  }

  private static Map<String, Object> run() {
    return new HashMap<>(
        Map.of(
            "line",
            LINE,
            "from",
            FROM,
            "to",
            TO,
            "seconds",
            120,
            "fromStop",
            true,
            "toStop",
            false,
            "day",
            "weekday",
            "band",
            "morning"));
  }

  private int count(String table) {
    return jdbc.queryForObject("select count(*) from " + table, Integer.class);
  }

  @Test
  void oneTicketBuysOnePieceAndLeavesNoOrderOrOwner() throws Exception {
    String first = ticket();
    assertThat(
            contracts
                .capture("observed-time", () -> send("times", first, time()))
                .value()
                .getStatusCode()
                .value())
        .isEqualTo(204);
    var again = send("times", first, time());
    assertThat(again.getStatusCode().value()).isEqualTo(403);
    assertThat(again.getBody().toString()).isEqualTo("{\"error\":\"observed_ticket\"}");
    assertThat(send("times", ticket(), time()).getStatusCode().value()).isEqualTo(204);
    assertThat(jdbc.queryForList("select * from observed_times"))
        .singleElement()
        .satisfies(
            row ->
                assertThat(row)
                    .containsOnlyKeys(
                        "line",
                        "station",
                        "day_kind",
                        "toward",
                        "service_day",
                        "minute",
                        "grade",
                        "basis",
                        "seen")
                    .containsEntry("seen", 2)
                    .containsEntry("minute", 481));
    String third = ticket();
    assertThat(
            contracts
                .capture("observed-run", () -> send("runs", third, run()))
                .value()
                .getStatusCode()
                .value())
        .isEqualTo(204);
    assertThat(jdbc.queryForMap("select * from observed_runs"))
        .doesNotContainKeys("service_day", "minute")
        .containsEntry("seconds", 120);
    assertThat(count("observed_tickets")).isZero();
  }

  @Test
  void refusesMissingForeignAndExpiredTickets() throws Exception {
    for (String ticket :
        Arrays.asList(
            null,
            "",
            "%%%",
            "AA==",
            Base64.getEncoder().encodeToString(new byte[32]),
            ticket(LocalDate.of(2026, 12, 22))))
      assertThat(send("times", ticket, time()).getStatusCode().value()).isEqualTo(403);
    assertThat(count("observed_times")).isZero();
  }

  @Test
  void badPiecesAreRefusedWithoutSpendingTheTicket() throws Exception {
    String ticket = ticket();
    var times =
        Map.<String, List<Object>>of(
            "line", List.of("none", ""),
            "station", List.of(TO, "s000001"),
            "toward", List.of(FROM),
            "day", List.of("sunday"),
            "departed",
                List.of(
                    "2026-12-22T12:02+09:00", "2026-12-14T11:59+09:00", "2026-12-21T08:01Z", "now"),
            "grade", List.of("急行"),
            "gradeBasis", List.of("rider"));
    times.forEach(
        (key, values) ->
            values.forEach(
                value -> {
                  var body = time();
                  body.put(key, value);
                  refused("times", ticket, body, key + "=" + value);
                }));
    for (String grade : List.of(" 急行", "a\u0007", "あ".repeat(33), "")) {
      var body = time();
      body.put("grade", grade);
      body.put("gradeBasis", "rider");
      refused("times", ticket, body, grade);
    }
    var runs =
        Map.<String, List<Object>>of(
            "seconds", List.of(0, 5, 125, 7210, -10),
            "band", List.of("noon"),
            "day", List.of(""),
            "to", List.of(FROM));
    runs.forEach(
        (key, values) ->
            values.forEach(
                value -> {
                  var body = run();
                  body.put(key, value);
                  refused("runs", ticket, body, key + "=" + value);
                }));
    for (String key : run().keySet()) {
      var body = run();
      body.remove(key);
      refused("runs", ticket, body, "no " + key);
    }
    assertThat(count("observed_tickets")).isOne();
  }

  private void refused(String path, String ticket, Map<String, Object> body, String why) {
    var response = send(path, ticket, body);
    assertThat(response.getStatusCode().value()).as(why).isEqualTo(400);
    assertThat(response.getBody().toString()).as(why).isEqualTo("{\"error\":\"observed_piece\"}");
  }

  @Test
  void afterMidnightBelongsToTheServiceDayBefore() throws Exception {
    var body = time();
    body.put("departed", "2026-12-22T00:12+09:00");
    body.put("grade", "あ".repeat(32));
    body.put("gradeBasis", "pattern");
    assertThat(send("times", ticket(), body).getStatusCode().value()).isEqualTo(204);
    assertThat(
            jdbc.queryForObject(
                "select concat(service_day,' ',minute,' ',basis) from observed_times",
                String.class))
        .isEqualTo("2026-12-21 1452 pattern");
  }

  @Test
  void timetableAppearsAfterTenDaysAndSaysWhatIsStillMissing() throws Exception {
    for (int day = 1; day <= 12; day++)
      for (int minute = 600; minute < 720; minute += 12)
        if (day <= 9 || minute < 1000)
          jdbc.update(
              "insert into observed_times values(?,?,?,?,?,?,?,?,1)",
              LINE,
              FROM,
              day <= 12 ? "weekday" : "holiday",
              TO,
              LocalDate.of(2026, 12, day),
              minute + day % 2,
              "急行",
              "pattern");
    jdbc.update(
        "insert into observed_times values(?,?,'holiday',?,'2026-12-20',600,'','',1)",
        LINE,
        FROM,
        TO);
    var response =
        contracts
            .capture(
                "observed-timetable",
                () ->
                    client
                        .get()
                        .uri("/api/observed/timetables?line=" + LINE + "&station=" + FROM)
                        .retrieve()
                        .toEntity(JsonNode.class))
            .value();
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("max-age=600, public");
    var body = response.getBody();
    assertThat(body.get("neededDays").asInt()).isEqualTo(10);
    assertThat(body.at("/directions/0/day").asString()).isEqualTo("holiday");
    assertThat(body.at("/directions/0/table/bands/0/state").asString()).isEqualTo("collecting");
    assertThat(body.at("/directions/1/table/days").asInt()).isEqualTo(12);
    assertThat(body.at("/directions/1/table/bands/0/state").asString()).isEqualTo("times");
    assertThat(body.at("/directions/1/table/departures")).hasSize(10);
    assertThat(body.at("/directions/1/table/departures/0/minute").asInt()).isBetween(600, 601);
    assertThat(body.at("/directions/1/table/departures/0/grade").asString()).isEqualTo("急行");
    assertThat(
            client
                .get()
                .uri("/api/observed/timetables?line=" + LINE + "&station=s000001")
                .retrieve()
                .toEntity(JsonNode.class)
                .getStatusCode()
                .value())
        .isEqualTo(400);
  }

  @Test
  void runsShowTheMiddleValueOnceTenAreSeen() throws Exception {
    for (var row : new int[][] {{110, 4}, {120, 5}, {300, 1}})
      jdbc.update(
          "insert into observed_runs values(?,?,?,1,1,'weekday','morning','','',?,?)",
          LINE,
          FROM,
          TO,
          row[0],
          row[1]);
    jdbc.update(
        "insert into observed_runs values(?,?,?,1,1,'weekday','day','','',100,9)", LINE, FROM, TO);
    var hops =
        contracts
            .capture(
                "observed-runs",
                () ->
                    client
                        .get()
                        .uri("/api/observed/runs?line=" + LINE)
                        .retrieve()
                        .toEntity(JsonNode.class))
            .value()
            .getBody()
            .get("hops");
    assertThat(hops).hasSize(1);
    assertThat(hops.at("/0/seconds").asInt()).isEqualTo(120);
    assertThat(hops.at("/0/seen").asInt()).isEqualTo(10);
  }

  @Test
  void forgetsTimesAfterNinetyDaysAndSpentAllowances() {
    for (String day : List.of("2026-09-22", "2026-09-23", "2026-09-24"))
      jdbc.update(
          "insert into observed_times values(?,?,'weekday',?,?,600,'','',1)", LINE, FROM, TO, day);
    for (String day : List.of("2026-12-22", "2026-12-23"))
      jdbc.update("insert into observed_tickets values(unhex(sha2(?,256)),?)", day, day);
    for (String day : List.of("2026-12-21", "2026-12-22"))
      jdbc.update("insert into observed_grants values(unhex(sha2('k',256)),?,1)", day);
    pieces.forget(LocalDate.of(2026, 12, 22));
    assertThat(jdbc.queryForList("select service_day from observed_times", String.class))
        .containsExactly("2026-09-23", "2026-09-24");
    assertThat(count("observed_tickets")).isOne();
    assertThat(count("observed_grants")).isOne();
  }
}
