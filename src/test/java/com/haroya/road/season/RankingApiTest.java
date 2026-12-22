package com.haroya.road.season;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.data.Offset.offset;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.record.api.PublicRecords;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RankingApiTest {
  private static final String MONTH = "2027-01";
  private static final String QUERY = "/rankings?category=monthlyQuests&month=";
  @Autowired JdbcTemplate jdbc;
  @Autowired TestClock clock;
  @Autowired QueryContracts contracts;
  @Autowired JsonMapper json;
  @MockitoSpyBean PublicRecords records;
  @MockitoSpyBean DeviceDirectory directory;
  private RestClient client;
  private DeviceFixture devices;
  private final List<Member> people = new ArrayList<>();
  private final List<Runnable> cleanup = new ArrayList<>();

  private record Member(String id, String mark, String nickname, RestClient client) {}

  @BeforeAll
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(Instant.parse("2026-12-31T15:00:00Z"));
    devices = new DeviceFixture(jdbc);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api")
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    register(102);
  }

  @BeforeEach
  void resetMonth() {
    clock.set(Instant.parse("2026-12-31T15:00:00Z"));
  }

  @AfterEach
  void clear() {
    cleanup.forEach(Runnable::run);
    cleanup.clear();
  }

  @AfterAll
  void release() {
    for (Member person : people) withdraw(person);
    devices.close();
  }

  private void clearScoresAfterTest() {
    var ids = people.stream().map(p -> new Object[] {p.id()}).toList();
    cleanup.add(
        () -> {
          jdbc.batchUpdate("delete from quest_completions where device=uuid_to_bin(?)", ids);
          jdbc.batchUpdate("delete from monthly_scores where device=uuid_to_bin(?)", ids);
          jdbc.batchUpdate("delete from all_time_scores where device=uuid_to_bin(?)", ids);
        });
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "2027-1", "2026-13", "2027-02", "0000-01", "2027-01-01", "garbage"})
  void rejectsInvalidMonths(String month) throws Exception {
    var response =
        contracts.capture("season-ranking-invalid", () -> get(client, QUERY + month)).value();
    assertThat(response.getStatusCode().value()).isEqualTo(400);
    assertThat(response.getBody().path("error").asString()).isEqualTo("month");
  }

  @Test
  void requiresTheCategoryAndMonth() {
    for (String path :
        List.of("/rankings?month=" + MONTH, "/rankings?category=unknown&month=" + MONTH)) {
      var response = get(client, path);
      assertThat(response.getStatusCode().value()).isEqualTo(400);
      assertThat(response.getBody().path("error").asString()).isEqualTo("category");
    }
    assertThat(get(client, "/rankings?category=monthlyQuests").getStatusCode().value())
        .isEqualTo(400);
  }

  @Test
  void hidesAllNamesAndPlacesUntilOneHundredEligiblePeople() throws Exception {
    clearScoresAfterTest();
    var first = people.getFirst();
    for (int i = 0; i < 101; i++) upload(people.get(i), MONTH, i < 4 ? 3 : 1);
    withdraw(first);
    cleanup.add(() -> publish(first.client()));
    exclude(people.get(1));
    var viewer = people.get(2);
    var small = contracts.capture("season-ranking-small", () -> board(viewer, MONTH)).value();
    assertHidden(small, 99);
    upload(people.getLast(), MONTH, 0);
    assertHidden(board(viewer, MONTH), 99);
    upload(people.getLast(), MONTH, 2);
    assertHidden(board(first, MONTH), 100);
    assertHidden(board(people.get(1), MONTH), 100);
    assertHidden(get(client, QUERY + MONTH).getBody(), 100);
    var ranking = board(viewer, MONTH);
    assertThat(ranking.get("participants").asInt()).isEqualTo(100);
    assertThat(ranking.get("me"))
        .isEqualTo(
            json.readTree(
                """
        {"value":3,"rank":1,"percentile":0.0,"public":true}
        """));
    assertEntries(ranking, 2, 3, 101);
    assertThat(ranking.at("/entries/2/rank").asInt()).isEqualTo(3);
    assertThat(ranking.at("/entries/2/value").asInt()).isEqualTo(2);
    upload(viewer, MONTH, 0);
    assertHidden(board(viewer, MONTH), 99);
  }

  @Test
  void limitsBothSidesAfterBlockingWithoutChangingRanksOrPopulation() throws Exception {
    clearScoresAfterTest();
    for (int i = 0; i < 101; i++) upload(people.get(i), "2026-12", i < 5 ? 3 : i < 10 ? 2 : 1);
    var viewer = people.get(10);
    assertHidden(contracts.capture("season-ranking-small", () -> board(viewer, MONTH)).value(), 0);
    clock.set(Instant.parse("2027-01-20T00:00:00Z"));
    var zero = board(people.getLast(), "2026-12");
    assertEntries(zero, 0, 1, 2);
    assertThat(zero.hasNonNull("me")).isFalse();
    var before = board(viewer, "2026-12");
    assertEntries(before, 0, 1, 2, 8, 9, 10, 11, 12);
    block(viewer, people.get(0));
    block(viewer, people.get(9));
    block(viewer, people.get(11));
    var result = contracts.capture("season-ranking-window", () -> board(viewer, "2026-12")).value();
    assertThat(json.writeValueAsBytes(result).length).isLessThan(1024);
    assertThat(result.path("month").asString()).isEqualTo("2026-12");
    assertThat(result.path("participants").asInt()).isEqualTo(101);
    assertThat(result.get("me")).isEqualTo(before.get("me"));
    assertThat(result.at("/me/value").asInt()).isEqualTo(1);
    assertThat(result.at("/me/rank").asInt()).isEqualTo(11);
    assertThat(result.at("/me/percentile").asDouble()).isCloseTo(1000.0 / 101, offset(1e-12));
    assertEntries(result, 1, 2, 3, 7, 8, 10, 12, 13);
    assertThat(result.at("/entries/3/rank").asInt()).isEqualTo(6);
    assertThat(result.at("/entries/3/value").asInt()).isEqualTo(2);
    assertThat(result.at("/entries/7/rank").asInt()).isEqualTo(11);
    assertEntries(board(people.get(3), "2026-12"), 0, 1, 2, 3, 4, 5);
    assertEntries(board(people.get(100), "2026-12"), 0, 1, 2, 98, 99, 100);
  }

  @Test
  void keepsTheSameSnapshotWhenAWithdrawalCommitsAfterCounting() throws Exception {
    clearScoresAfterTest();
    upload(people.getFirst(), MONTH, 1);
    assertHidden(
        contracts.capture("season-ranking-small", () -> board(people.getFirst(), MONTH)).value(),
        1);
    for (Member person : people.subList(1, 100)) upload(person, MONTH, 1);
    doAnswer(
            call -> {
              withdraw(people.getFirst());
              cleanup.add(() -> publish(people.getFirst().client()));
              return call.callRealMethod();
            })
        .when(records)
        .summary(any());
    var viewer = people.get(50);
    var result = board(viewer, MONTH);
    assertThat(result.path("participants").asInt()).isEqualTo(100);
    assertEntries(result, 0, 1, 2, 48, 49, 50, 51, 52);
    assertHidden(board(viewer, MONTH), 99);
  }

  @ParameterizedTest
  @CsvSource({
    "distance,30.7",
    "stations,4",
    "dayDistance,15.3",
    "dayLines,3",
    "prefectures,2",
    "allTimeStations,104"
  })
  void comparesOnlyPositiveScoresInTheRequestedPeriod(String category, double value) {
    clearScoresAfterTest();
    var member = people.getFirst();
    upload(member, "2026-12", 0);
    var path = "/rankings?category=" + category;
    var empty = get(client, path);
    assertThat(empty.getStatusCode().value()).isEqualTo(200);
    assertThat(empty.getBody().path("participants").asInt()).isZero();
    score(0, 4);
    var result = get(member.client(), path + "&comparison=1.0").getBody();
    assertThat(result.path("category").asString()).isEqualTo(category);
    if (category.equals("allTimeStations")) assertThat(result.hasNonNull("month")).isFalse();
    else assertThat(result.path("month").asString()).isEqualTo(MONTH);
    assertThat(result.path("participants").asInt()).isOne();
    assertThat(result.path("entries").toString()).isEqualTo("[]");
    assertThat(result.at("/me/value").asDouble()).isEqualTo(value);
    assertThat(result.at("/me/public").asBoolean()).isTrue();
    assertThat(result.at("/me/rank").asInt()).isOne();
    assertThat(get(people.get(1).client(), path + "&comparison=1").getBody().hasNonNull("me"))
        .isFalse();
  }

  @Test
  void generalBoardProtectsSmallGroupsAndUnlistedReports() {
    clearScoresAfterTest();
    for (int i = 0; i < 99; i++) score(i, 4);
    var reporter = people.getFirst().client();
    for (var path : List.of("/rankings?category=stations", "/rankings?category=allTimeStations")) {
      var board = get(reporter, path).getBody();
      assertThat(board.path("participants").asInt()).isEqualTo(99);
      assertThat(board.path("entries").toString()).isEqualTo("[]");
      assertThat(board.at("/me/value").asInt()).isPositive();
      assertThat(get(client, path + "&comparison=2").getBody().hasNonNull("me")).isFalse();
    }
    clearReportsAfterTest(people.getFirst());
    assertThat(
            report(
                    reporter,
                    Map.of("category", "stations", "month", MONTH, "mark", people.get(1).mark()))
                .getStatusCode()
                .value())
        .isEqualTo(400);
    score(99, 4);
    assertThat(get(reporter, "/rankings?category=stations").getBody().path("entries").size())
        .isEqualTo(100);
  }

  @Test
  void includesEveryTenthPlaceTieWithoutPromotingHiddenOrLowerRows() throws Exception {
    clearScoresAfterTest();
    pad(13, 101, MONTH);
    for (int i = 0; i < 9; i++) score(i, 20);
    score(9, 10);
    score(10, 10);
    score(11, 5);
    score(12, 25);
    exclude(people.get(12));
    var low = people.get(11);
    block(low, people.getFirst());
    var result =
        contracts
            .capture(
                "season-general-monthly",
                () -> get(low.client(), "/rankings?category=stations&month=" + MONTH))
            .value()
            .getBody();
    assertThat(result.path("participants").asInt()).isEqualTo(100);
    assertEntries(result, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
    assertThat(result.at("/entries/7/rank").asInt()).isEqualTo(1);
    assertThat(result.at("/entries/8/rank").asInt()).isEqualTo(10);
    assertThat(result.at("/entries/9/rank").asInt()).isEqualTo(10);
    assertThat(result.path("me").hasNonNull("rank")).isFalse();
    assertThat(result.at("/me/percentile").asDouble()).isCloseTo(11.0, offset(1e-12));
    assertThat(
            get(people.get(9).client(), "/rankings?category=stations")
                .getBody()
                .at("/me/rank")
                .asInt())
        .isEqualTo(10);
    var excluded = get(people.get(12).client(), "/rankings?category=stations").getBody().path("me");
    assertThat(excluded.path("excluded").asBoolean()).isTrue();
    assertThat(excluded.hasNonNull("percentile")).isFalse();
    assertThat(excluded.hasNonNull("rank")).isFalse();
  }

  @Test
  void limitsMassTiesAfterBlockingAndRejectsUnlistedTargets() {
    clearScoresAfterTest();
    for (int i = 0; i < 102; i++) score(i, 10);
    var reporter = people.getFirst();
    block(reporter, people.get(1));
    var board = get(reporter.client(), "/rankings?category=allTimeStations").getBody();
    assertThat(board.path("participants").asInt()).isEqualTo(102);
    assertThat(board.path("entries").size()).isEqualTo(100);
    assertThat(board.at("/entries/99/mark").asString()).isEqualTo(people.get(100).mark());
    assertThat(
            report(
                    reporter.client(),
                    Map.of("category", "allTimeStations", "mark", people.getLast().mark()))
                .getStatusCode()
                .value())
        .isEqualTo(400);
  }

  @Test
  void guestComparisonNeitherRegistersNorChangesTheBoard() throws Exception {
    clearScoresAfterTest();
    String path = "/rankings?category=stations";
    assertThat(get(client, path + "&comparison=4").getBody().hasNonNull("me")).isFalse();
    pad(2, 100, MONTH);
    score(0, 5);
    score(1, 4);
    var before = get(client, path).getBody();
    var compared =
        contracts
            .capture("season-general-guest", () -> get(client, path + "&comparison=4.0"))
            .value()
            .getBody();
    assertThat(compared.path("entries")).isEqualTo(before.path("entries"));
    assertThat(compared.path("participants").asInt()).isEqualTo(100);
    assertThat(compared.at("/me/value").asInt()).isEqualTo(4);
    assertThat(compared.at("/me/percentile").asDouble()).isEqualTo(1);
    assertThat(compared.at("/me/public").booleanValue()).isFalse();
    assertThat(compared.path("me").hasNonNull("rank")).isFalse();
    assertThat(get(client, path + "&comparison=0").getBody().hasNonNull("me")).isFalse();
    assertThat(get(client, path).getBody()).isEqualTo(before);
    var distance = get(client, "/rankings?category=distance&comparison=30.7").getBody();
    assertThat(distance.at("/me/value").asDouble()).isEqualTo(30.7);
    assertThat(distance.at("/me/percentile").asDouble()).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "stations&comparison=-1",
        "stations&comparison=0.1",
        "dayLines&comparison=1001",
        "prefectures&comparison=48",
        "distance&comparison=NaN",
        "distance&comparison=1.01",
        "dayDistance&comparison=5000.1",
        "allTimeStations&comparison=10001",
        "stations&month=2027-02",
        "stations&month=bad",
        "allTimeStations&month=2027-01"
      })
  void rejectsInvalidPeriodsAndComparisons(String query) {
    assertThat(get(client, "/rankings?category=" + query).getStatusCode().value()).isEqualTo(400);
  }

  @Test
  void withdrawalPreservesPercentilesWithoutRestoringNamesOnRepublication() throws Exception {
    clearScoresAfterTest();
    pad(2, 100, MONTH);
    score(0, 8);
    score(1, 4);
    var member = people.get(1);
    withdraw(member);
    try {
      var monthly = get(member.client(), "/rankings?category=stations").getBody();
      var total =
          contracts
              .capture(
                  "season-general-total",
                  () -> get(member.client(), "/rankings?category=allTimeStations"))
              .value()
              .getBody();
      for (var board : List.of(monthly, total)) {
        assertEntries(board, 0);
        assertThat(board.path("participants").asInt()).isEqualTo(100);
        assertThat(board.at("/me/public").booleanValue()).isFalse();
        assertThat(board.at("/me/percentile").asDouble()).isEqualTo(1);
      }
    } finally {
      publish(member.client());
    }
    assertEntries(get(client, "/rankings?category=stations").getBody(), 0);
    assertEntries(get(client, "/rankings?category=allTimeStations").getBody(), 0);
  }

  @Test
  void concurrentReplacementCannotSplitGuestComparisonAndEntries() {
    clearScoresAfterTest();
    pad(1, 100, MONTH);
    score(0, 8);
    doAnswer(
            call -> {
              score(0, 3);
              return call.callRealMethod();
            })
        .doCallRealMethod()
        .when(directory)
        .findAll(any());
    var result = get(client, "/rankings?category=stations&comparison=5").getBody();
    assertThat(result.at("/entries/0/value").asInt()).isEqualTo(8);
    assertThat(result.at("/me/percentile").asDouble()).isEqualTo(1);
    assertThat(get(client, "/rankings?category=stations").getBody().at("/entries/0/value").asInt())
        .isEqualTo(3);
  }

  @Test
  void rejectsSelfInventedBlockedPrivateAndUnlistedReports() throws Exception {
    clearScoresAfterTest();
    for (int i = 0; i < 10; i++) score(i, 10);
    score(10, 5);
    pad(11, 102, MONTH);
    var reporter = people.getFirst();
    var request = Map.of("category", "stations", "month", MONTH, "mark", people.get(1).mark());
    assertThat(report(client, request).getStatusCode().value()).isEqualTo(401);
    for (String mark :
        List.of(reporter.mark(), "unknown", people.get(10).mark(), people.get(11).mark())) {
      assertThat(
              report(
                      reporter.client(),
                      Map.of("category", "stations", "month", MONTH, "mark", mark))
                  .getStatusCode()
                  .value())
          .isEqualTo(400);
    }
    block(reporter, people.get(1));
    assertThat(
            contracts
                .capture("season-general-invalid", () -> report(reporter.client(), request))
                .value()
                .getStatusCode()
                .value())
        .isEqualTo(400);
    withdraw(people.get(1));
    cleanup.add(() -> publish(people.get(1).client()));
    assertThat(report(people.get(2).client(), request).getStatusCode().value()).isEqualTo(400);
    exclude(people.get(3));
    assertThat(
            report(
                    reporter.client(),
                    Map.of("category", "stations", "month", MONTH, "mark", people.get(3).mark()))
                .getStatusCode()
                .value())
        .isEqualTo(400);
  }

  @Test
  void rejectsReportsWithInvalidPeriodsCategoriesOrMarks() {
    var reporter = people.getFirst();
    var target = people.get(1).mark();
    for (var body :
        List.of(
            Map.of("category", "stations", "mark", target),
            Map.of("category", "stations", "month", "2027-02", "mark", target),
            Map.of("category", "monthlyQuests", "month", MONTH, "mark", target),
            Map.of("category", "allTimeStations", "month", MONTH, "mark", target),
            Map.of("category", "stations", "month", MONTH),
            Map.of("month", MONTH, "mark", target))) {
      var response = report(reporter.client(), body);
      assertThat(response.getStatusCode().value()).isEqualTo(400);
    }
  }

  @Test
  void reportRetainsFirstScoreEvenAfterReplacementOrWithdrawal() throws Exception {
    clearScoresAfterTest();
    pad(1, 100, MONTH);
    score(0, 4);
    var reporter = people.get(1);
    var target = people.getFirst();
    var request =
        Map.of("category", "distance", "month", MONTH, "mark", target.mark(), "value", 999);
    clearReportsAfterTest(reporter);
    assertThat(
            contracts
                .capture("season-general-report", () -> report(reporter.client(), request))
                .value()
                .getStatusCode()
                .value())
        .isEqualTo(204);
    score(0, 8);
    assertThat(
            contracts
                .capture("season-general-report", () -> report(reporter.client(), request))
                .value()
                .getStatusCode()
                .value())
        .isEqualTo(204);
    withdraw(target);
    cleanup.add(() -> publish(target.client()));
    assertThat(
            contracts
                .capture("season-general-retry", () -> report(reporter.client(), request))
                .value()
                .getStatusCode()
                .value())
        .isEqualTo(204);
    assertThat(
            jdbc.queryForList(
                "select score from ranking_reports where reporter=uuid_to_bin(?) and subject=uuid_to_bin(?) and season_month=? and category='distance'",
                Double.class,
                reporter.id(),
                target.id(),
                MONTH))
        .containsExactly(30.7);
  }

  @Test
  void distinctCategoriesMonthsReportersAndTargetsHaveSeparateReports() {
    clearScoresAfterTest();
    var first = people.get(0);
    var second = people.get(1);
    clearReportsAfterTest(first);
    clearReportsAfterTest(second);
    pad(4, 102, MONTH);
    pad(3, 102, "2026-12");
    score(2, 4, "2026-12");
    score(2, 8);
    score(3, 4);
    for (var body :
        List.of(
            Map.of("category", "stations", "month", MONTH, "mark", people.get(2).mark()),
            Map.of("category", "stations", "month", MONTH, "mark", people.get(3).mark()),
            Map.of("category", "stations", "month", "2026-12", "mark", people.get(2).mark()),
            Map.of("category", "dayDistance", "month", MONTH, "mark", people.get(2).mark()))) {
      for (var member : List.of(first, second))
        assertThat(report(member.client(), body).getStatusCode().value()).isEqualTo(204);
    }
    for (var member : List.of(first, second))
      assertThat(
              jdbc.queryForList(
                  "select score from ranking_reports where reporter=uuid_to_bin(?)",
                  Double.class,
                  member.id()))
          .containsExactlyInAnyOrder(4.0, 4.0, 8.0, 15.3);
  }

  @Test
  void simultaneousAllTimeReportsWithNullMonthCreateOneRow() throws Exception {
    clearScoresAfterTest();
    pad(1, 100, MONTH);
    score(0, 4);
    var reporter = people.get(1);
    clearReportsAfterTest(reporter);
    var body =
        json.createObjectNode()
            .put("category", "allTimeStations")
            .put("mark", people.getFirst().mark())
            .putNull("month");
    var start = new CyclicBarrier(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var results = new ArrayList<Future<Integer>>();
      for (int i = 0; i < 2; i++)
        results.add(
            pool.submit(
                () -> {
                  start.await(10, TimeUnit.SECONDS);
                  return report(reporter.client(), body).getStatusCode().value();
                }));
      for (var result : results) assertThat(result.get(20, TimeUnit.SECONDS)).isEqualTo(204);
    }
    assertThat(
            report(
                    reporter.client(),
                    Map.of("category", "allTimeStations", "mark", people.getFirst().mark()))
                .getStatusCode()
                .value())
        .isEqualTo(204);
    assertThat(
            jdbc.queryForList(
                "select score from ranking_reports where reporter=uuid_to_bin(?) and category='allTimeStations'",
                Integer.class,
                reporter.id()))
        .containsExactly(104);
  }

  private void clearReportsAfterTest(Member reporter) {
    cleanup.add(
        () ->
            jdbc.update(
                "delete from ranking_reports where reporter=uuid_to_bin(?)", reporter.id()));
  }

  private ResponseEntity<JsonNode> report(RestClient requester, Object body) {
    return requester.post().uri("/rankings/reports").body(body).retrieve().toEntity(JsonNode.class);
  }

  private void pad(int from, int until, String month) {
    var rows = people.subList(from, until).stream().map(p -> new Object[] {p.id(), month}).toList();
    jdbc.batchUpdate(
        "insert into monthly_scores(device,season_month,distance,stations,day_distance,day_lines,prefectures,visible) values(uuid_to_bin(?),?,1,1,1,1,1,false)",
        rows);
    if (month.equals(MONTH))
      jdbc.batchUpdate(
          "insert into all_time_scores values(uuid_to_bin(?),1)",
          people.subList(from, until).stream().map(p -> new Object[] {p.id()}).toList());
  }

  private void score(int index, int stations) {
    score(index, stations, MONTH);
  }

  private void score(int index, int stations, String month) {
    var values =
        Map.of(
            "distance",
            stations * 7.5 + 0.7,
            "stations",
            stations,
            "dayDistance",
            15.3,
            "dayLines",
            3,
            "prefectures",
            2);
    assertThat(
            people
                .get(index)
                .client()
                .put()
                .uri("/me/scores")
                .body(Map.of("month", month, "values", values, "allTimeStations", stations + 100))
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(200);
  }

  private void assertHidden(JsonNode result, int count) {
    assertThat(result)
        .isEqualTo(
            json.readTree(
                """
        {"month":"2027-01","category":"monthlyQuests","participants":%d,"entries":[]}
        """
                    .formatted(count)));
  }

  private void assertEntries(JsonNode result, int... indices) {
    var entries = result.path("entries");
    assertThat(entries.size()).isEqualTo(indices.length);
    for (int i = 0; i < indices.length; i++) {
      var row = entries.get(i);
      var member = people.get(indices[i]);
      assertThat(row.size()).isEqualTo(4);
      assertThat(row.path("mark").asString()).isEqualTo(member.mark());
      assertThat(row.path("nickname").asString()).isEqualTo(member.nickname());
    }
  }

  private void register(int count) throws Exception {
    for (int i = 0; i < count; i++) {
      String name = UUID.randomUUID().toString().substring(0, 12);
      var issued = DeviceFixture.issue(jdbc, name);
      String token = issued.get("token").asString();
      byte[] hash =
          MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
      devices.track(hash);
      var authenticated = client.mutate().defaultHeaders(h -> h.setBearerAuth(token)).build();
      people.add(
          new Member(
              devices.idFor(hash).toString(), issued.get("mark").asString(), name, authenticated));
      publish(authenticated);
    }
    people.sort(Comparator.comparing(Member::id));
  }

  private void publish(RestClient authenticated) {
    assertThat(
            authenticated
                .put()
                .uri("/me/record")
                .body(Map.of("ridden", List.of(), "visited", List.of()))
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(200);
  }

  private void upload(Member member, String month, int count) {
    var ids =
        List.of(month + "-odakyu", month + "-distance", month + "-kanagawa").subList(0, count);
    var values =
        Map.of("distance", 0, "stations", 0, "dayDistance", 0, "dayLines", 0, "prefectures", 0);
    var body =
        Map.of("month", month, "values", values, "allTimeStations", 0, "completedQuests", ids);
    assertThat(
            member
                .client()
                .put()
                .uri("/me/scores")
                .body(body)
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(200);
  }

  private void withdraw(Member person) {
    assertThat(
            person
                .client()
                .delete()
                .uri("/me/record")
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(204);
  }

  private void exclude(Member person) {
    jdbc.update("insert into ranking_exclusions(device) values(uuid_to_bin(?))", person.id());
    cleanup.add(
        () ->
            jdbc.update("delete from ranking_exclusions where device=uuid_to_bin(?)", person.id()));
  }

  private void block(Member viewer, Member target) {
    var path = "/people/" + target.mark() + "/block";
    assertThat(
            viewer.client().put().uri(path).retrieve().toBodilessEntity().getStatusCode().value())
        .isEqualTo(204);
    cleanup.add(() -> viewer.client().delete().uri(path).retrieve().toBodilessEntity());
  }

  private JsonNode board(Member member, String month) {
    var response = get(member.client(), QUERY + month);
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    return response.getBody();
  }

  private ResponseEntity<JsonNode> get(RestClient requester, String path) {
    return requester.get().uri(path).retrieve().toEntity(JsonNode.class);
  }
}
