package com.haroya.road.riders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.riders.api.Timetables;
import com.haroya.road.riders.fixture.BlindTickets;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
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
  @Autowired ObservedCleanup cleanup;
  @Autowired Folds folds;
  @Autowired PublishedTimes published;
  @Autowired SigningKeys keys;
  private static KeyPair KEY;
  private RestClient client;

  @BeforeAll
  static void key() throws Exception {
    KEY = BlindTickets.pair();
  }

  @BeforeEach
  void setup(@LocalServerPort int port) {
    clock.set(NOW);
    BlindTickets.insert(jdbc, "2026Q4", LocalDate.of(2026, 10, 1), KEY);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (req, res) -> {})
            .build();
  }

  @AfterEach
  void cleanup() {
    jdbc.update("delete from observed_spent where key_id>''");
    jdbc.update("delete from observed_keys where id>''");
    jdbc.update("delete from observed_grants where granted>0");
    jdbc.update("delete from observed_times where seen>0");
    jdbc.update("delete from observed_runs where seen>0");
    jdbc.update("delete from observed_minutes where days>0");
    jdbc.update("delete from observed_tallies where seen>0");
    jdbc.update("delete from published_times where days>0");
  }

  private static String ticket(KeyPair signer, byte[] message, String keyId) throws Exception {
    var signature = Signature.getInstance("RSASSA-PSS");
    signature.setParameter(BlindRsa.PSS);
    signature.initSign(signer.getPrivate());
    signature.update(message);
    return BlindTickets.header(message, signature.sign(), keyId);
  }

  private static String ticket() throws Exception {
    return ticket(KEY, BlindTickets.random(32), "2026Q4");
  }

  private ResponseEntity<JsonNode> send(String path, String ticket, Map<String, Object> body) {
    var request = client.post().uri("/api/observed/" + path);
    if (ticket != null) request.header("X-Observed-Ticket", ticket);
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
    assertThat(jdbc.queryForList("select * from observed_spent"))
        .hasSize(3)
        .allSatisfy(row -> assertThat(row).containsOnlyKeys("key_id", "message_hash"));
  }

  @Test
  void refusesMissingMalformedAndForeignTickets() throws Exception {
    byte[] message = BlindTickets.random(32);
    String good = ticket(KEY, message, "2026Q4");
    var parts = good.split("[.]");
    var tickets =
        Arrays.asList(
            null,
            "",
            "%%%",
            "..",
            parts[0] + "." + parts[1],
            good + ".",
            good + "=",
            parts[0] + "=." + parts[1] + ".2026Q4",
            parts[0] + "." + parts[1] + "==.2026Q4",
            parts[0].substring(1) + "." + parts[1] + ".2026Q4",
            parts[0] + "." + parts[1].substring(4) + ".2026Q4",
            parts[0] + "." + parts[1] + ".2027Q1",
            parts[0] + "." + parts[1] + ".2026q4",
            BlindTickets.header(message, new byte[256], "2026Q4"),
            BlindTickets.header(
                BlindTickets.random(32), Base64.getUrlDecoder().decode(parts[1]), "2026Q4"),
            ticket(BlindTickets.pair(), message, "2026Q4"),
            ticket(KEY, new byte[31], "2026Q4"));
    for (String ticket : tickets) {
      var refused = send("times", ticket, time());
      assertThat(refused.getStatusCode().value()).as(ticket).isEqualTo(403);
      assertThat(refused.getBody().toString()).isEqualTo("{\"error\":\"observed_ticket\"}");
    }
    assertThat(count("observed_times")).isZero();
    assertThat(count("observed_spent")).isZero();
    assertThat(send("times", good, time()).getStatusCode().value()).isEqualTo(204);
  }

  @RepeatedTest(3)
  void oneTicketSentTwiceAtTheSameTimeStoresOnePiece() throws Exception {
    String ticket = ticket();
    var gate = new CyclicBarrier(2);
    Callable<Integer> spend =
        () -> {
          gate.await(10, TimeUnit.SECONDS);
          return send("times", ticket, time()).getStatusCode().value();
        };
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var results = pool.invokeAll(List.of(spend, spend), 20, TimeUnit.SECONDS);
      assertThat(List.of(results.getFirst().get(), results.getLast().get()))
          .containsExactlyInAnyOrder(204, 403);
    }
    assertThat(jdbc.queryForObject("select sum(seen) from observed_times", Integer.class)).isOne();
    assertThat(count("observed_spent")).isOne();
  }

  @Test
  void aFinishedQuarterIsAcceptedForEightDaysAndThenForgotten() throws Exception {
    var next = BlindTickets.pair();
    BlindTickets.insert(jdbc, "2027Q1", LocalDate.of(2027, 1, 1), next);
    clock.set(Instant.parse("2027-01-08T14:59:59Z"));
    var body = time();
    body.put("departed", "2027-01-08T08:01+09:00");
    byte[] message = BlindTickets.random(32);
    assertThat(send("times", ticket(KEY, message, "2026Q4"), body).getStatusCode().value())
        .isEqualTo(204);
    assertThat(send("times", ticket(next, message, "2027Q1"), body).getStatusCode().value())
        .isEqualTo(204);
    String late = ticket();
    cleanup.run();
    assertThat(count("observed_spent")).isEqualTo(2);
    clock.set(Instant.parse("2027-01-08T15:00:00Z"));
    assertThat(send("times", late, body).getStatusCode().value()).isEqualTo(403);
    assertThat(send("times", ticket(next, message, "2027Q1"), body).getStatusCode().value())
        .isEqualTo(403);
    cleanup.run();
    assertThat(jdbc.queryForList("select key_id from observed_spent", String.class))
        .containsExactly("2027Q1");
  }

  private JsonNode published() {
    return client.get().uri("/api/observed/keys").retrieve().body(JsonNode.class).get("keys");
  }

  private static List<String> texts(JsonNode keys, String field) {
    var values = new ArrayList<String>();
    keys.forEach(k -> values.add(k.get(field).asString()));
    return values;
  }

  @Test
  void keysForThisQuarterAndTheNextFourAreMadeOnceAndPublished() throws Exception {
    cleanup.prepare();
    var first = contracts.capture("observed-keys", this::published).value();
    assertThat(texts(first, "id"))
        .containsExactly("2026Q4", "2027Q1", "2027Q2", "2027Q3", "2027Q4");
    assertThat(first.get(0).propertyNames())
        .containsExactlyInAnyOrder("id", "spki", "signsFrom", "signsUntil", "acceptsUntil");
    assertThat(texts(first, "signsFrom").getFirst()).isEqualTo("2026-10-01");
    assertThat(texts(first, "signsUntil").getFirst()).isEqualTo("2027-01-01");
    assertThat(texts(first, "acceptsUntil").getFirst()).isEqualTo("2027-01-09");
    assertThat(texts(first, "spki"))
        .doesNotHaveDuplicates()
        .startsWith(Base64.getEncoder().encodeToString(KEY.getPublic().getEncoded()))
        .allSatisfy(
            spki -> {
              var key =
                  (RSAPublicKey)
                      KeyFactory.getInstance("RSA")
                          .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(spki)));
              assertThat(key.getModulus().bitLength()).isEqualTo(2048);
              assertThat(key.getPublicExponent()).isEqualTo(65537);
            });
    cleanup.prepare();
    assertThat(published()).isEqualTo(first);
    clock.set(Instant.parse("2026-12-31T15:00:00Z"));
    cleanup.prepare();
    assertThat(texts(published(), "id"))
        .containsExactly("2026Q4", "2027Q1", "2027Q2", "2027Q3", "2027Q4", "2028Q1");
    clock.set(Instant.parse("2027-01-08T15:00:00Z"));
    assertThat(texts(published(), "id")).startsWith("2027Q1").hasSize(5);
    assertThat(texts(published(), "spki")).startsWith(first.get(1).get("spki").asString());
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
                    "2026-12-22T12:02+09:00", "2026-12-17T11:59+09:00", "2026-12-21T08:01Z", "now"),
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
    assertThat(count("observed_spent")).isZero();
    var oldest = time();
    oldest.put("departed", "2026-12-17T12:00+09:00");
    assertThat(send("times", ticket, oldest).getStatusCode().value()).isEqualTo(204);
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

  private JsonNode directions() {
    return client
        .get()
        .uri("/api/observed/timetables?line=" + LINE + "&station=" + FROM)
        .retrieve()
        .body(JsonNode.class)
        .get("directions");
  }

  @Test
  void timetableAppearsAfterTenDaysAndSaysWhatIsStillMissing(@Autowired Timetables timetables)
      throws Exception {
    for (int day = 1; day <= 12; day++)
      for (int minute = 600; minute < 720; minute += 12)
        jdbc.update(
            "insert into observed_times values(?,?,?,?,?,?,?,?,1)",
            LINE,
            FROM,
            "weekday",
            TO,
            LocalDate.of(2026, 12, day),
            minute + day % 2,
            "急行",
            "pattern");
    jdbc.update(
        "insert into observed_times values(?,?,'holiday',?,'2026-12-13',600,'','',1)",
        LINE,
        FROM,
        TO);
    assertThat(directions()).isEmpty();
    cleanup.run();
    assertThat(count("observed_times")).isZero();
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
    assertThat(timetables.directions(LINE, FROM))
        .extracting(Timetables.Direction::day)
        .containsExactly("weekday", "holiday");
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

  private String open(String path) {
    return client.get().uri("/api/open/timetables" + path).retrieve().body(String.class);
  }

  private void ridden(int days) {
    for (int day = 1; day <= days; day++)
      for (int minute = 600; minute < 720; minute += 12)
        jdbc.update(
            "insert into observed_times values(?,?,'weekday',?,?,?,'急行','pattern',1)",
            LINE,
            FROM,
            TO,
            LocalDate.of(2026, 12, day),
            minute);
    jdbc.update(
        "insert into observed_times values(?,?,'weekday',?,'2026-12-01',900,'','',1)",
        LINE,
        FROM,
        TO);
  }

  @Test
  void riderTimesAreOpenDataOnlyOnceTheTimetableShowsThem() throws Exception {
    ridden(9);
    cleanup.run();
    assertThat(count("observed_minutes")).isPositive();
    assertThat(open(".csv").lines()).hasSize(1);
    assertThat(open("")).contains("公開している路線はまだありません");
    jdbc.update("delete from observed_minutes where days>0");
    jdbc.update("delete from observed_tallies where seen>0");
    ridden(12);
    cleanup.run();
    contracts.capture(
        "observed-publish",
        () -> {
          published.publish(LINE);
          return null;
        });
    var shown = new ArrayList<String>();
    for (var departure : directions().get(0).at("/table/departures"))
      shown.add(
          "都営,新宿線,8bc738b932,篠崎,s003565,瑞江,s003667,weekday,%02d:%02d,急行,%d,riders"
              .formatted(
                  departure.get("minute").asInt() / 60,
                  departure.get("minute").asInt() % 60,
                  departure.get("days").asInt()));
    assertThat(shown).hasSize(10);
    assertThat(open(".csv").lines().skip(1)).containsExactlyElementsOf(shown);
    assertThat(open(".csv?line=unknown").lines()).hasSize(1);
    assertThat(open("")).contains("新宿線", "<td>1</td>", "<td>10</td>");
    assertThat(open("?line=" + LINE))
        .contains("篠崎 → 瑞江", "10時", "急行", "利用者の記録")
        .doesNotContain("運営者の記録", "2026-12", "15時");
    clock.set(Instant.parse("2027-05-01T03:00:00Z"));
    cleanup.run();
    assertThat(count("published_times")).isZero();
    assertThat(open(".csv").lines()).hasSize(1);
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

  private void seen(String day, int minute, String grade, String basis) {
    jdbc.update(
        "insert into observed_times values(?,?,'weekday',?,?,?,?,?,1)",
        LINE,
        FROM,
        TO,
        day,
        minute,
        grade,
        basis);
  }

  private List<String> minutes() {
    return jdbc.queryForList(
        "select concat_ws(' ',month,minute,grade,basis,days) from observed_minutes order by 1",
        String.class);
  }

  private List<String> tallies() {
    return jdbc.queryForList(
        "select concat_ws(' ',month,measure,band,amount,seen) from observed_tallies order by 1",
        String.class);
  }

  @Test
  void aServiceDayIsFoldedOnTheSixthDayAndNotBefore() throws Exception {
    seen("2026-12-22", 500, "", "");
    seen("2026-12-22", 501, "急行", "rider");
    seen("2026-12-22", 512, "急行", "pattern");
    seen("2026-12-22", 1452, "", "");
    clock.set(Instant.parse("2026-12-27T17:59:00Z"));
    var last = time();
    last.put("departed", "2026-12-23T02:59+09:00");
    assertThat(send("times", ticket(), last).getStatusCode().value()).isEqualTo(204);
    cleanup.run();
    assertThat(count("observed_times")).isEqualTo(5);
    assertThat(minutes()).isEmpty();
    clock.set(Instant.parse("2026-12-27T18:00:00Z"));
    last.put("departed", "2026-12-23T02:59+09:00");
    assertThat(send("times", ticket(), last).getStatusCode().value()).isEqualTo(400);
    var batch = folds.due();
    assertThat(batch).containsExactly(new Folds.Batch(LocalDate.of(2026, 12, 22), LINE));
    contracts.capture(
        "observed-fold",
        () -> {
          folds.fold(batch.getFirst());
          return null;
        });
    assertThat(count("observed_times")).isZero();
    assertThat(minutes())
        .containsExactly(
            "2026-12-01 1452   1",
            "2026-12-01 1619   1",
            "2026-12-01 500 急行 rider 1",
            "2026-12-01 512 急行 pattern 1");
    assertThat(tallies())
        .containsExactly(
            "2026-12-01 days  0 1",
            "2026-12-01 gap morning 12 1",
            "2026-12-01 gap night 167 1",
            "2026-12-01 hour morning 2 1",
            "2026-12-01 hour night 1 2");
    folds.fold(batch.getFirst());
    cleanup.run();
    assertThat(tallies()).hasSize(5).contains("2026-12-01 days  0 1");
  }

  @Test
  void aFailureBetweenFoldingAndDeletingLeavesTheDayForTheNextRun() {
    seen("2026-12-10", 500, "", "");
    jdbc.execute(
        """
        create table observed_hold (
          line varchar(32) not null, station varchar(16) not null, day_kind varchar(8) not null,
          toward varchar(16) not null, service_day date not null, minute smallint not null,
          grade varchar(32) character set utf8mb4 collate utf8mb4_0900_bin not null,
          basis varchar(7) not null,
          foreign key (line, station, day_kind, toward, service_day, minute, grade, basis)
          references observed_times (line, station, day_kind, toward, service_day, minute, grade, basis)
        ) character set ascii collate ascii_bin
        """);
    try {
      jdbc.update(
          """
          insert into observed_hold
          select line,station,day_kind,toward,service_day,minute,grade,basis from observed_times
          """);
      assertThatThrownBy(cleanup::run).isInstanceOf(DataIntegrityViolationException.class);
      assertThat(count("observed_times")).isOne();
      assertThat(minutes()).isEmpty();
      assertThat(tallies()).isEmpty();
    } finally {
      jdbc.execute("drop table observed_hold");
    }
    cleanup.run();
    assertThat(count("observed_times")).isZero();
    assertThat(minutes()).containsExactly("2026-12-01 500   1");
  }

  @RepeatedTest(3)
  void twoRunsAtTheSameTimeFoldADayOnce() throws Exception {
    for (int minute = 500; minute < 540; minute += 4) seen("2026-12-10", minute, "", "");
    var batch = folds.due().getFirst();
    var gate = new CyclicBarrier(2);
    Callable<Void> fold =
        () -> {
          gate.await(10, TimeUnit.SECONDS);
          folds.fold(batch);
          return null;
        };
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var result : pool.invokeAll(List.of(fold, fold), 30, TimeUnit.SECONDS)) result.get();
    }
    assertThat(minutes()).hasSize(10).allMatch(row -> row.endsWith(" 1"));
    assertThat(tallies()).contains("2026-12-01 days  0 1", "2026-12-01 gap morning 4 9");
  }

  @Test
  void storedFoldsGiveTheTableThatDatedRowsGave() {
    var seen = new ArrayList<DatedMerge.Sighting>();
    long first = LocalDate.of(2026, 11, 20).toEpochDay();
    for (var s : MergeTest.ridden(12, 0.5, 25, 0.5, 1))
      seen.add(new DatedMerge.Sighting(first + s.day(), s.minute(), "", false));
    jdbc.batchUpdate(
        "insert into observed_times values(?,?,'weekday',?,?,?,'','',1)",
        seen.stream()
            .map(s -> new Object[] {LINE, FROM, TO, LocalDate.ofEpochDay(s.day()), s.minute()})
            .toList());
    cleanup.run();
    var before = DatedMerge.table(seen);
    var after =
        folds
            .tables(LINE, FROM, Comparator.comparing(Folds.Side::dayKind))
            .get(new Folds.Side(TO, "weekday"));
    assertThat(before.departures()).hasSizeGreaterThan(20);
    assertThat(after.days()).isEqualTo(25);
    assertThat(after.departures())
        .extracting(d -> d.minute() + " " + d.days())
        .containsExactlyElementsOf(
            before.departures().stream().map(d -> d.minute() + " " + d.days()).toList());
  }

  @Test
  void forgetsOldMonthsMinutesSeenOnceAndFinishedAllowances() {
    for (String month : List.of("2026-07-01", "2026-08-01", "2026-10-01", "2026-11-01")) {
      for (int days : new int[] {1, 2})
        jdbc.update(
            "insert into observed_minutes values(?,?,'weekday',?,?,?,'','',?)",
            LINE,
            FROM,
            TO,
            month,
            600 + days,
            days);
      for (String grade : List.of("急行", "快速"))
        jdbc.update(
            "insert into observed_minutes values(?,?,'weekday',?,?,603,?,'rider',1)",
            LINE,
            FROM,
            TO,
            month,
            grade);
      jdbc.update(
          "insert into observed_tallies values(?,?,'weekday',?,?,'days','',0,3)",
          LINE,
          FROM,
          TO,
          month);
    }
    for (String day : List.of("2026-12-21", "2026-12-22"))
      jdbc.update("insert into observed_grants values(unhex(sha2('k',256)),?,1)", day);
    clock.set(Instant.parse("2026-11-30T14:59:59Z"));
    cleanup.run();
    assertThat(minutes())
        .containsExactly(
            "2026-07-01 602   2",
            "2026-07-01 603 快速 rider 1",
            "2026-07-01 603 急行 rider 1",
            "2026-08-01 602   2",
            "2026-08-01 603 快速 rider 1",
            "2026-08-01 603 急行 rider 1",
            "2026-10-01 601   1",
            "2026-10-01 602   2",
            "2026-10-01 603 快速 rider 1",
            "2026-10-01 603 急行 rider 1",
            "2026-11-01 601   1",
            "2026-11-01 602   2",
            "2026-11-01 603 快速 rider 1",
            "2026-11-01 603 急行 rider 1");
    clock.set(NOW);
    cleanup.run();
    cleanup.run();
    assertThat(minutes())
        .containsExactly(
            "2026-08-01 602   2",
            "2026-08-01 603 快速 rider 1",
            "2026-08-01 603 急行 rider 1",
            "2026-10-01 602   2",
            "2026-10-01 603 快速 rider 1",
            "2026-10-01 603 急行 rider 1",
            "2026-11-01 601   1",
            "2026-11-01 602   2",
            "2026-11-01 603 快速 rider 1",
            "2026-11-01 603 急行 rider 1");
    assertThat(tallies())
        .containsExactly("2026-08-01 days  0 3", "2026-10-01 days  0 3", "2026-11-01 days  0 3");
    assertThat(count("observed_grants")).isOne();
  }
}
