package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@IntegrationTest
class LineApiTest {
  @Autowired FeedStore store;
  @Autowired FeedPolicy policy;
  @Autowired FeedCleanup cleanup;

  private static final String LINE = "72d0b41dc2";
  private static final Instant NOW = Instant.parse("2026-12-22T00:00:00Z");

  @LocalServerPort int port;
  @Autowired QueryContracts contracts;
  @Autowired TestClock clock;
  @Autowired JdbcTemplate jdbc;

  private ResponseEntity<JsonNode> get(String path) {
    return RestClient.create("http://localhost:" + port)
        .get()
        .uri("/api/lines/" + path)
        .exchange(
            (req, res) ->
                ResponseEntity.status(res.getStatusCode())
                    .headers(res.getHeaders())
                    .body(res.bodyTo(JsonNode.class)));
  }

  @Test
  void allLinesWithoutDemand() throws Exception {
    clock.set(NOW);
    var result = contracts.capture("odpt-lines-status", () -> get("status")).value();
    assertThat(result.getStatusCode().value()).isEqualTo(200);
    assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");
    var body = result.getBody();
    assertThat(body.path("source").asString()).contains("ODPT");
    assertThat(body.path("items").size()).isGreaterThan(100);
    assertThat(body.path("items").values())
        .anySatisfy(
            line -> {
              assertThat(line.path("line").asString()).isEqualTo("72d0b41dc2");
              assertThat(line.path("official").isArray()).isTrue();
              assertThat(line.path("estimates").size()).isZero();
              assertThat(line.path("reason").asString()).isEqualTo("noData");
            });
  }

  @Test
  void unknownLine() throws Exception {
    var result = contracts.capture("odpt-lines-missing", () -> get("missing/delays")).value();
    assertThat(result.getStatusCode().value()).isEqualTo(404);
    assertThat(result.getBody().path("error").asString()).isEqualTo("not_found");
  }

  private void save(Instant at, int seconds) {
    var batch =
        LineDelaysTest.batch(
            at,
            LineDelaysTest.trains(
                at, "odpt.RailDirection:OuterLoop", seconds, seconds, seconds, seconds, seconds));
    store.saveDelays(true, new LineDelays().update(batch));
  }

  @AfterEach
  void clear() {
    jdbc.update("delete from odpt_delays where line=? or line=?", LINE, "8bc738b932");
    jdbc.update("delete from odpt_feeds where operator_id='Toei'");
  }

  @Test
  void oneDayWithGapsAndNewestIssuePerBucket() throws Exception {
    clock.set(NOW.plusSeconds(299));
    var path = LINE + "/delays";
    assertThat(
            contracts
                .capture("odpt-lines-empty", () -> get(path))
                .value()
                .getBody()
                .path("items")
                .size())
        .isZero();
    save(NOW.minusSeconds(86400), 120);
    save(NOW.minusSeconds(86100), 0);
    contracts.capture(
        "odpt-lines-write",
        () -> {
          save(NOW.plusSeconds(200), 210);
          return true;
        });
    save(NOW.plusSeconds(180), 120);
    var response = contracts.capture("odpt-lines-day", () -> get(path)).value();
    var body = response.getBody();
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    assertThat(body.path("estimated").asBoolean()).isTrue();
    assertThat(body.path("intervalSec").asInt()).isEqualTo(300);
    assertThat(body.path("from").asString()).isEqualTo(NOW.minusSeconds(86100).toString());
    assertThat(body.path("items").size()).isEqualTo(2);
    assertThat(body.at("/items/0/medianSeconds").asDouble()).isZero();
    assertThat(body.at("/items/1/medianSeconds").asDouble()).isEqualTo(210);
    assertThat(body.at("/items/1/asOf").asString()).isEqualTo(NOW.plusSeconds(200).toString());
    assertThat(body.at("/items/1/bucket").asString()).isEqualTo(NOW.toString());
    assertThat(body.toString()).doesNotContain("number", "serviceDay", "positionAt");
  }

  @Test
  void deletesAtThirtyDaysAndAtChallengeBoundary() {
    var end = policy.challengeEnd();
    var cutoff = end.minusSeconds(30L * 86400);
    save(cutoff, 0);
    save(end.minusSeconds(60), 0);
    clock.set(end.minusMillis(1));
    cleanup.run();
    assertThat(count()).isEqualTo(2);
    clock.set(end);
    assertThat(get(LINE + "/delays").getBody().path("items").size()).isZero();
    cleanup.run();
    assertThat(count()).isZero();
    clock.set(NOW);
    save(NOW.minusSeconds(30L * 86400), 0);
    save(NOW.minusSeconds(30L * 86400 - 300), 0);
    assertThat(count()).isEqualTo(2);
    cleanup.run();
    assertThat(count()).isOne();
  }

  private int count() {
    return jdbc.queryForObject(
        "select count(*) from odpt_delays where line=?", Integer.class, LINE);
  }

  @Test
  void concurrentRefreshAndReadDoNotLoadAgain(@Autowired ObjectMapper mapper) throws Exception {
    clock.set(NOW);
    try (var fake = new FakeOdpt();
        var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var relay =
          new OdptRelay(
              clock.withZone(ZoneOffset.UTC),
              new OdptClient(mapper, fake.base(), fake.base(), Duration.ofSeconds(4)),
              store,
              new OdptTokens(OdptRelayTest.randomKey(), "", ""),
              Operator.select(mapper, "Toei", ""),
              policy);
      fake.body = OdptRelayTest.TRAIN.replace("2026-12-22T02:59:59+0900", NOW.toString());
      var barrier = new CyclicBarrier(12);
      var calls =
          IntStream.range(0, 12)
              .mapToObj(
                  i ->
                      pool.submit(
                          () -> {
                            barrier.await(5, TimeUnit.SECONDS);
                            relay.trains();
                            return relay.lineStatus();
                          }))
              .toList();
      for (var call : calls)
        assertThat(call.get(10, TimeUnit.SECONDS)).isEqualTo(relay.lineStatus());
      assertThat(fake.count("Train")).isOne();
      assertThat(fake.count("TrainInformation")).isZero();
      fake.body =
          """
        [{"odpt:railway":"odpt.Railway:Toei.Shinjuku","odpt:trainInformationText":{"ja":"見合わせ"},"odpt:trainInformationCause":{"ja":"雨"},"odpt:trainInformationRange":{"ja":"区間"},"odpt:timeOfOrigin":"2026-12-21T23:58:00Z"}]
        """;
      relay.notices();
      var line =
          relay.lineStatus().items().stream()
              .filter(l -> l.line().equals("8bc738b932"))
              .findFirst()
              .orElseThrow();
      assertThat(line.official().getFirst().cause()).isEqualTo("雨");
      assertThat(line.official().getFirst().range()).isEqualTo("区間");
      assertThat(line.official().getFirst().timeOfOrigin()).isEqualTo(NOW.minusSeconds(120));
      assertThat(line.estimates().getFirst().reason()).isEqualTo("tooFewTrains");
      assertThat(line.estimates().getFirst().estimated()).isTrue();
      assertThat(store.delays("8bc738b932", NOW, NOW))
          .singleElement()
          .satisfies(
              point -> {
                assertThat(point.asOf()).isEqualTo(NOW);
                assertThat(point.trainCount()).isOne();
                assertThat(point.medianSeconds()).isNull();
              });
      clock.set(NOW.plusSeconds(601));
      relay.expireDelays();
      assertThat(relay.lineStatus().items())
          .allSatisfy(
              l -> {
                assertThat(l.official()).isEmpty();
                assertThat(l.estimates()).isEmpty();
              });
      assertThat(fake.requests.size()).isEqualTo(3);
    }
  }

  @Test
  void historyFailureCannotTriggerAnotherExternalCall(@Autowired ObjectMapper mapper)
      throws Exception {
    clock.set(NOW);
    try (var fake = new FakeOdpt()) {
      var failing =
          new FeedStore(null, mapper) {
            @Override
            <T> Saved<T> read(StoredFeed.Key key, TypeReference<T> type) {
              return null;
            }

            @Override
            void save(StoredFeed.Key key, Saved<?> data) {}

            @Override
            void saveDelays(boolean challenge, List<LineDelays.Estimate> estimates) {
              throw new DataAccessResourceFailureException("unavailable");
            }
          };
      var relay =
          new OdptRelay(
              clock.withZone(ZoneOffset.UTC),
              new OdptClient(mapper, fake.base(), fake.base(), Duration.ofSeconds(4)),
              failing,
              new OdptTokens(OdptRelayTest.randomKey(), "", ""),
              Operator.select(mapper, "Toei", ""),
              policy);
      fake.body = OdptRelayTest.TRAIN.replace("2026-12-22T02:59:59+0900", NOW.toString());
      assertThat(relay.trains().items()).hasSize(1);
      assertThat(relay.trains().items()).hasSize(1);
      assertThat(fake.count("Train")).isOne();
    }
  }
}
