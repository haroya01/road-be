package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

@IntegrationTest
class DelayWatchTest {
  private static final Instant EVENING = Instant.parse("2026-12-23T08:58:00Z");
  @Autowired TestClock time;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired FeedStore store;
  @Autowired FeedPolicy policy;
  @Autowired FeedCleanup cleanup;
  @Autowired QueryContracts contracts;
  @Autowired DelayWatch configured;
  private FakeOdpt server;
  private DelayWatch watch;

  @BeforeEach
  void start() throws IOException {
    server = new FakeOdpt();
    String key = OdptRelayTest.randomKey();
    var clock = time.withZone(ZoneOffset.UTC);
    var relay =
        new OdptRelay(
            clock,
            new OdptClient(mapper, server.base(), server.base(), Duration.ofSeconds(3)),
            store,
            new OdptTokens(key, key, ""),
            Operator.select(mapper, "Toei,YokohamaMunicipal", ""),
            policy);
    watch = new DelayWatch(relay, store, policy, clock, "2026-12-30");
  }

  @AfterEach
  void stop() {
    server.close();
    jdbc.update("delete from odpt_delay_steps where day>='2026-12-01'");
    jdbc.update("delete from odpt_feeds where operator_id in ('Toei','YokohamaMunicipal')");
  }

  private void collect(Instant at, String station, int delay) {
    time.set(at);
    String row =
        """
        {"odpt:railway":"odpt.Railway:Toei.Shinjuku","odpt:trainNumber":"%s",
         "odpt:fromStation":"odpt.Station:Toei.Shinjuku.%s","odpt:trainType":"odpt.TrainType:Toei.%s",
         "odpt:railDirection":"odpt.RailDirection:Eastbound","odpt:delay":%d,"dc:date":"%s"}""";
    server.body =
        "["
            + row.formatted("1", station, "Local", delay, at)
            + ","
            + row.formatted("2", "A", "Express", 0, at)
            + "]";
    watch.collect();
  }

  private void ride(Instant at, int delay) {
    collect(at, "A", 0);
    collect(at.plusSeconds(61), "B", delay);
    collect(at.plusSeconds(122), "A", delay);
  }

  @ParameterizedTest
  @CsvSource({
    "2026-12-22T21:59:59Z,false",
    "2026-12-22T22:00:00Z,true",
    "2026-12-23T00:59:59Z,true",
    "2026-12-23T01:00:00Z,false",
    "2026-12-23T07:59:59Z,false",
    "2026-12-23T08:00:00Z,true",
    "2026-12-23T13:59:59Z,true",
    "2026-12-23T14:00:00Z,false",
    "2026-12-29T13:59:59Z,true",
    "2026-12-29T22:00:00Z,false"
  })
  void onlyBusyHoursBeforeTheLastDay(Instant at, boolean open) {
    assertThat(watch.open(at)).isEqualTo(open);
    assertThat(configured.open(at)).isFalse();
  }

  @Test
  void nothingIsAskedOutsideBusyHours() {
    collect(Instant.parse("2026-12-23T03:00:00Z"), "A", 0);
    assertThat(server.requests).isEmpty();
  }

  @Test
  void sameStepsAddUpWithoutTrainNumbers() {
    ride(EVENING, 180);
    ride(EVENING.plusSeconds(1200), 180);
    assertThat(server.callsFor("YokohamaMunicipal")).isZero();
    assertThat(server.count("Train")).isEqualTo(6);
    var rows = jdbc.queryForList("select * from odpt_delay_steps");
    assertThat(rows).hasSize(1);
    assertThat(rows.getFirst())
        .containsEntry("station", "s003667")
        .containsEntry("train_type", "odpt.TrainType:Toei.Local")
        .containsEntry("trains", 2)
        .containsEntry("challenge", false)
        .doesNotContainKey("number");
    assertThat(((Number) rows.getFirst().get("before_minutes")).intValue()).isZero();
    assertThat(((Number) rows.getFirst().get("after_minutes")).intValue()).isEqualTo(3);
    assertThat(((Number) rows.getFirst().get("hour")).intValue()).isEqualTo(18);
  }

  @Test
  void oneStatementPerStep() throws Exception {
    var step =
        new DelayStep.Key(
            LocalDate.parse("2026-12-23"), (byte) 8, "r", "", "t", "s", (short) 0, (short) 1);
    contracts.capture(
        "odpt-steps-write",
        () -> {
          store.addSteps(true, Map.of(step, 1));
          return true;
        });
    assertThat(count()).isOne();
  }

  @Test
  void upstreamFailureIsSkipped() {
    server.status = 503;
    collect(EVENING, "A", 0);
    assertThat(server.count("Train") + server.count("Railway")).isPositive();
    assertThat(jdbc.queryForObject("select count(*) from odpt_delay_steps", Integer.class))
        .isZero();
  }

  @Test
  void removedAfterThirtyDaysAndAtTheEndOfTheChallenge() {
    var day = LocalDate.parse("2026-12-23");
    for (boolean challenge : new boolean[] {true, false})
      store.addSteps(
          challenge,
          Map.of(
              new DelayStep.Key(day, (byte) 8, "r" + challenge, "", "t", "s", (short) 0, (short) 1),
              1));
    time.set(Instant.parse("2027-01-21T14:59:59Z"));
    cleanup.run();
    assertThat(count()).isEqualTo(2);
    time.set(Instant.parse("2027-01-21T15:00:00Z"));
    cleanup.run();
    assertThat(count()).isZero();
    store.addSteps(
        true,
        Map.of(
            new DelayStep.Key(
                LocalDate.parse("2027-03-12"), (byte) 8, "r", "", "t", "s", (short) 0, (short) 1),
            1));
    time.set(policy.challengeEnd());
    cleanup.run();
    assertThat(count()).isZero();
  }

  private int count() {
    return jdbc.queryForObject("select count(*) from odpt_delay_steps", Integer.class);
  }
}
