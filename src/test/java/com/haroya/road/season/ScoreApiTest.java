package com.haroya.road.season;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.record.api.RecordWithdrawn;
import com.haroya.road.season.api.QuestBadges;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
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
import org.junit.jupiter.params.provider.CsvSource;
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

@IntegrationTest
class ScoreApiTest {
  private static final String MAX =
      """
      {"month":"2027-01","values":{"distance":100000,"stations":10000,"dayDistance":5000,
      "dayLines":1000,"prefectures":47},"allTimeStations":10000,
      "completedQuests":["2027-01-odakyu","2027-01-kanagawa","2027-01-distance"]}
      """;
  private static final String SMALL =
      """
      {"month":"2027-01","values":{"distance":101.2,"stations":2,"dayDistance":50.6,
      "dayLines":1,"prefectures":1},"allTimeStations":3%s}
      """;
  private static final String NONE = SMALL.formatted(",\"completedQuests\":[]");
  @Autowired JdbcTemplate jdbc;
  @Autowired TestClock clock;
  @Autowired QueryContracts contracts;
  private RestClient client;
  private DeviceFixture devices;
  private String id;

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(Instant.parse("2027-01-01T00:00:00Z"));
    devices = new DeviceFixture(jdbc);
    var base =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api")
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {});
    var issued =
        base.build()
            .post()
            .uri("/devices")
            .body(Map.of("nickname", UUID.randomUUID().toString().substring(0, 12)))
            .retrieve()
            .body(JsonNode.class);
    String token = issued.get("token").asString();
    byte[] hash =
        MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    id = devices.idFor(hash).toString();
    client = base.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token).build();
  }

  @AfterEach
  void cleanup() {
    withdraw();
    jdbc.update("delete from quest_completions where device=uuid_to_bin(?)", id);
    jdbc.update("delete from monthly_scores where device=uuid_to_bin(?)", id);
    jdbc.update("delete from all_time_scores where device=uuid_to_bin(?)", id);
    devices.close();
  }

  @Test
  void retriesReplaceBothScoresAndOmissionPreservesCompletions() throws Exception {
    publish();
    var first = contracts.capture("season-scores-first", () -> put(MAX)).value();
    assertThat(first.getStatusCode().value()).isEqualTo(200);
    assertThat(first.getBody().path("month").asString()).isEqualTo("2027-01");
    accept(MAX);
    assertThat(score()).isEqualTo("100000.0/10000/5000.0/1000/47/10000");
    accept(SMALL.formatted(""));
    assertThat(score()).isEqualTo("101.2/2/50.6/1/1/3");
    assertThat(done())
        .containsExactlyInAnyOrder("2027-01-distance", "2027-01-kanagawa", "2027-01-odakyu");
    assertThat(
            contracts
                .capture("season-scores-replace", () -> put(MAX))
                .value()
                .getStatusCode()
                .value())
        .isEqualTo(200);
    accept(SMALL.formatted(",\"completedQuests\":[\"2027-01-distance\"]"));
    assertThat(done()).containsExactly("2027-01-distance");
    assertThat(
            contracts
                .capture("season-scores-clear", () -> put(NONE))
                .value()
                .getStatusCode()
                .value())
        .isEqualTo(200);
    assertThat(done()).isEmpty();
  }

  @Test
  void preservesTheRankingCountOnOmissionAndResetsItOnClear() {
    publish();
    accept(SMALL.formatted(""));
    assertThat(completedCount()).isZero();
    accept(MAX);
    accept(SMALL.formatted(""));
    assertThat(completedCount()).isEqualTo(3);
    accept(NONE);
    assertThat(completedCount()).isZero();
  }

  private int completedCount() {
    return jdbc.queryForObject(
        "select completed_count from monthly_scores where device=uuid_to_bin(?) and season_month='2027-01'",
        Integer.class,
        id);
  }

  @Test
  void badgesOnlyIncludeVisiblePastCompletionsInQuestOrder(@Autowired QuestBadges badges)
      throws Exception {
    publish();
    accept(MAX);
    accept(MAX.replace("2027-01", "2026-12"));
    var device = UUID.fromString(id);
    assertThat(contracts.capture("season-ranking-badges", () -> badges.forDevice(device)).value())
        .containsExactly(
            new QuestBadges.Badge("2026-12", "2026-12-odakyu", "小田急線に乗る"),
            new QuestBadges.Badge("2026-12", "2026-12-distance", "100km乗る"),
            new QuestBadges.Badge("2026-12", "2026-12-kanagawa", "神奈川県で降りる"));
    clock.set(Instant.parse("2027-01-31T15:00:00Z"));
    var all = badges.forDevice(device);
    assertThat(all).hasSize(6);
    assertThat(all.getFirst().month()).isEqualTo("2027-01");
    withdraw();
    assertThat(badges.forDevice(device)).isEmpty();
  }

  @Test
  void rejectsMissingAndUnexpectedValues() {
    publish();
    error(put("{}"), 400, "month");
    error(put(NONE.replace("\"allTimeStations\":3,", "")), 400, "value");
    error(put(NONE.replace("\"stations\":2,", "")), 400, "value");
    error(put(NONE.replace("\"stations\":2", "\"extra\":0,\"stations\":2")), 400, "value");
    assertThat(visible()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "distance,-0.1", "distance,100000.1", "distance,1e400", "distance,100.12",
    "stations,10001", "stations,1.5", "stations,'\"2\"'", "stations,null",
    "dayDistance,5000.1", "dayLines,1001", "prefectures,48", "allTimeStations,10001",
    "dayDistance,102", "prefectures,3", "allTimeStations,1"
  })
  void rejectsOutOfRangeAndInconsistentScores(String field, String value) {
    publish();
    error(
        put(NONE.replaceFirst("\"" + field + "\":[0-9.]+", "\"" + field + "\":" + value)),
        400,
        "value");
    assertThat(visible()).isEmpty();
  }

  @Test
  void acceptsZeroScoresWithoutCompletions() {
    publish();
    accept(
        """
        {"month":"2027-01","values":{"distance":0,"stations":0,"dayDistance":0,
         "dayLines":0,"prefectures":0},"allTimeStations":0}
        """);
    assertThat(score()).isEqualTo("0.0/0/0.0/0/0/0");
    assertThat(done()).isEmpty();
  }

  @Test
  void requiresAuthenticationAndAPublicRecord() throws Exception {
    var unknown =
        client
            .put()
            .uri("/me/scores")
            .headers(h -> h.setBearerAuth(UUID.randomUUID().toString()))
            .contentType(MediaType.APPLICATION_JSON)
            .body(MAX)
            .retrieve()
            .toEntity(JsonNode.class);
    error(unknown, 401, "unauthorized");
    error(
        contracts.capture("season-scores-private", () -> put(MAX)).value(), 403, "record_private");
    assertThat(visible()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "null",
        "[null]",
        "[1]",
        "[\"unknown\"]",
        "[\"2027-01-odakyu\",\"2026-12-distance\"]",
        "[\"2027-01-odakyu\",\"2027-01-odakyu\"]",
        "[\"a\",\"b\",\"c\",\"d\"]"
      })
  void invalidCompletionsLeaveBothScoresAndAchievementsIntact(String input) {
    publish();
    accept(MAX);
    error(put(SMALL.formatted(",\"completedQuests\":" + input)), 400, "completed_quests");
    assertThat(score()).isEqualTo("100000.0/10000/5000.0/1000/47/10000");
    assertThat(done()).hasSize(3);
  }

  @Test
  void closesDecemberAtTheStartOfJanuaryFourthInTokyo() {
    publish();
    clock.set(Instant.parse("2027-01-03T14:59:59.999999Z"));
    accept(MAX.replace("2027-01", "2026-12"));
    error(put(NONE.replace("2027-01", "2026-11")), 400, "month_closed");
    clock.set(Instant.parse("2027-01-03T15:00:00Z"));
    error(put(NONE.replace("2027-01", "2026-12")), 400, "month_closed");
    assertThat(done()).hasSize(3);
    accept(NONE);
    assertThat(visible()).containsExactly("2026-12", "2027-01");
  }

  @ParameterizedTest
  @ValueSource(strings = {"2027-02", "2027-1", "2027-00", "2026-13", "0000-01", ""})
  void rejectsFutureAndInvalidMonths(String month) {
    publish();
    error(put(NONE.replace("2027-01", month)), 400, "month");
  }

  @Test
  void unavailableSeasonCannotAcceptEvenEmptyCompletions() {
    clock.set(Instant.parse("2028-01-01T00:00:00Z"));
    publish();
    error(put(NONE.replace("2027-01", "2028-01")), 503, "season_unavailable");
  }

  @Test
  void withdrawalHidesAllMonthsAndOnlyNewUploadsRestoreVisibility() {
    publish();
    accept(MAX);
    accept(MAX.replace("2027-01", "2026-12"));
    assertThat(visible()).containsExactly("2026-12", "2027-01");
    assertThat(withdraw()).isEqualTo(204);
    error(put(NONE), 403, "record_private");
    publish();
    assertThat(visible()).isEmpty();
    assertThat(done()).hasSize(6);
    accept(NONE);
    assertThat(visible()).containsExactly("2027-01");
    assertThat(done())
        .containsExactlyInAnyOrder("2026-12-distance", "2026-12-kanagawa", "2026-12-odakyu");
  }

  @Test
  void visibilityRollsBackWithThePublisher(
      @Autowired TransactionTemplate tx, @Autowired ApplicationEventPublisher events) {
    publish();
    accept(MAX);
    tx.executeWithoutResult(
        status -> {
          events.publishEvent(new RecordWithdrawn(UUID.fromString(id)));
          assertThat(visible()).isEmpty();
          status.setRollbackOnly();
        });
    assertThat(visible()).containsExactly("2027-01");
  }

  @Test
  void concurrentWithdrawalAlwaysWinsVisibility() throws Exception {
    publish();
    var start = new CyclicBarrier(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var upload =
          executor.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return put(MAX).getStatusCode().value();
              });
      var deletion =
          executor.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return withdraw();
              });
      assertThat(deletion.get(20, TimeUnit.SECONDS)).isEqualTo(204);
      int status = upload.get(20, TimeUnit.SECONDS);
      assertThat(status).isIn(200, 403);
      assertThat(visible()).isEmpty();
      assertThat(done()).hasSize(status == 200 ? 3 : 0);
    }
  }

  private void publish() {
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

  private int withdraw() {
    return client.delete().uri("/me/record").retrieve().toBodilessEntity().getStatusCode().value();
  }

  private void accept(String body) {
    assertThat(put(body).getStatusCode().value()).isEqualTo(200);
  }

  private ResponseEntity<JsonNode> put(String body) {
    return client
        .put()
        .uri("/me/scores")
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .retrieve()
        .toEntity(JsonNode.class);
  }

  private static void error(ResponseEntity<JsonNode> response, int status, String code) {
    assertThat(response.getStatusCode().value()).isEqualTo(status);
    assertThat(response.getBody().path("error").asString()).isEqualTo(code);
  }

  private List<String> visible() {
    return jdbc.queryForList(
        "select season_month from monthly_scores where device=uuid_to_bin(?) and visible order by season_month",
        String.class,
        id);
  }

  private List<String> done() {
    return jdbc.queryForList(
        "select quest_id from quest_completions where device=uuid_to_bin(?)", String.class, id);
  }

  private String score() {
    return jdbc.queryForObject(
        """
        select concat_ws('/', distance, stations, day_distance, day_lines, prefectures, all_time_stations)
        from monthly_scores join all_time_scores using(device) where device=uuid_to_bin(?)
        """,
        String.class,
        id);
  }
}
