package com.haroya.road.odpt;

import static com.haroya.road.odpt.OdptRelayTest.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.common.ApiException;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import tools.jackson.databind.ObjectMapper;

@IntegrationTest
class OdptStoreTest {
  private static final String FARE =
      """
      [{"odpt:fromStation":"odpt.Station:Toei.Shinjuku.A","odpt:toStation":"odpt.Station:Toei.Shinjuku.B",
        "odpt:ticketFare":200,"odpt:icCardFare":198,"dc:date":"2026-12-20T18:00:00Z","unused":"discard"}]
      """;
  private static final String NOTICE =
      """
      [{"odpt:railway":"odpt.Railway:Toei.Shinjuku","odpt:trainInformationText":{"ja":"試験","en":"discard"},
      "dc:date":"2026-12-21T17:59:59Z","dc:valid":"2026-12-21T18:02:59Z","odpt:frequency":120}]
      """;
  @Autowired TestClock time;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired FeedStore store;
  @Autowired FeedPolicy policy;
  private FakeOdpt server;
  private OdptRelay relay;
  private final String token = OdptRelayTest.randomKey();

  @BeforeEach
  void start() throws IOException {
    time.set(NOW);
    server = new FakeOdpt();
    server.body = FARE;
    relay = restart("Toei");
  }

  private OdptRelay restart(String operators) throws IOException {
    return new OdptRelay(
        time.withZone(ZoneOffset.UTC),
        new OdptClient(mapper, server.base(), server.base(), Duration.ofSeconds(3)),
        store,
        new OdptTokens(token, token, ""),
        Operator.select(mapper, operators, ""),
        policy);
  }

  private FeedCleanup configure(String profiles, String operators, String... settings) {
    var environment =
        new MockEnvironment()
            .withProperty("ODPT_TOKEN", token)
            .withProperty("ODPT_CHALLENGE_TOKEN", token)
            .withProperty("odpt.operators", operators);
    if (!profiles.isEmpty()) environment.setActiveProfiles(profiles.split(","));
    for (String setting : settings) {
      var pair = setting.split("=", 2);
      environment.setProperty(pair[0], pair[1]);
    }
    try (var context = new AnnotationConfigApplicationContext()) {
      context.setEnvironment(environment);
      context.register(OdptConfiguration.class, FeedCleanup.class);
      context.registerBean(Clock.class, () -> time.withZone(ZoneOffset.UTC));
      context.registerBean(ObjectMapper.class, () -> mapper);
      context.registerBean(FeedStore.class, () -> store);
      context.registerBean(
          "fakeClient",
          OdptClient.class,
          () -> new OdptClient(mapper, server.base(), server.base(), Duration.ofSeconds(3)),
          bean -> bean.setPrimary(true));
      context.refresh();
      relay = context.getBean(OdptRelay.class);
      return context.getBean(FeedCleanup.class);
    }
  }

  @AfterEach
  void stop() {
    server.close();
    jdbc.update(
        "delete from odpt_feeds where operator_id in ('Toei','Keio','Tobu','JR-East','Keikyu','Seibu','Sotetsu','Tokyu')");
  }

  private OdptRelay.Result<OdptRelay.Fare> fare() {
    return relay.fares("s003565", "s003667");
  }

  @Test
  void defaultChallengeSelectionUsesCatalogCapabilitiesWithoutStandardToken() {
    configure("", "", "ODPT_TOKEN=");
    server.body = OdptRelayTest.TRAIN;
    assertThat(relay.trains().items())
        .extracting(TrainBoard.Train::operator)
        .containsExactly("Keio");
    server.body = NOTICE;
    var notices = relay.notices();
    assertThat(notices.complete()).isTrue();
    assertThat(notices.items()).extracting(OdptRelay.Notice::operator).containsExactly("Keio");
    relay.fares("s004674", "s004714");
    assertThat(server.count("Train")).isEqualTo(4);
    assertThat(server.count("TrainInformation")).isEqualTo(6);
    assertThat(server.callsFor("Keio")).isEqualTo(3);
    assertThat(server.callsFor("JR-East")).isEqualTo(2);
    assertThat(server.callsFor("Tobu")).isEqualTo(3);
    assertThat(server.callsFor("Keikyu")).isEqualTo(3);
    assertThat(server.callsFor("Seibu")).isOne();
    assertThat(server.callsFor("Sotetsu")).isOne();
    assertThat(server.callsFor("Tokyu")).isOne();
    assertThat(server.callsFor("Toei")).isZero();
  }

  @Test
  void missingChallengeTokenLeavesStandardNoticesAvailable() {
    configure("", "Toei,Keio", "ODPT_CHALLENGE_TOKEN=");
    server.body = NOTICE;
    var notices = relay.notices();
    assertThat(notices.complete()).isTrue();
    assertThat(notices.items()).extracting(OdptRelay.Notice::operator).containsExactly("Toei");
    assertThat(notices.source()).doesNotContain("京王電鉄");
    assertThat(server.callsFor("Keio")).isZero();
  }

  @Test
  void challengeListCanBeNarrowedOrEmpty() {
    configure("", "", "ODPT_TOKEN=", "ODPT_CHALLENGE_OPERATORS=Tobu");
    relay.trains();
    assertThat(server.count("Train")).isOne();
    assertThat(server.callsFor("Tobu")).isEqualTo(2);
    configure("", "", "ODPT_TOKEN=", "ODPT_CHALLENGE_OPERATORS=");
    assertThatThrownBy(relay::trains).isInstanceOf(ApiException.class);
    assertThat(server.count("Train")).isOne();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "prod", "local,prod", "local,production", "local"})
  void onlyLocalCanKeepPositions(String profiles) {
    if (profiles.isEmpty()) configure("", "Toei");
    else configure(profiles, "Toei", "road.odpt.once=" + !profiles.equals("local"));
    server.body = OdptRelayTest.TRAIN;
    relay.trains();
    time.set(NOW.plusSeconds(60));
    relay.trains();
    assertThat(server.count("Train")).isEqualTo(2);
    assertThat(count()).isOne();
  }

  @Test
  void onceReplaysOriginalDataEvenAfterCleanupAndRestart(@Autowired QueryContracts contracts)
      throws Exception {
    var cleanup = configure("local", "Toei");
    var first = fare();
    var reverse = relay.fares("s003667", "s003565");
    assertThat(first.items()).hasSize(1);
    assertThat(reverse.items()).isEmpty();
    server.body = NOTICE;
    var notices = relay.notices();
    assertThat(notices.items()).hasSize(1);
    server.body = OdptRelayTest.TRAIN;
    var board = contracts.capture("odpt-once-refresh", relay::trains).value();
    assertThat(board.items()).hasSize(1);
    assertThat(mapper.valueToTree(board).has("nextUpdateAt")).isFalse();
    assertThat(mapper.valueToTree(notices).has("nextUpdateAt")).isFalse();
    assertThat(mapper.valueToTree(first).has("nextUpdateAt")).isFalse();
    assertThat(count()).isEqualTo(5);
    for (int step = 0; step < 3; step++) {
      if (step == 1) {
        time.set(NOW.plus(Duration.ofDays(100)));
        cleanup.run();
      }
      if (step == 2) configure("local", "Toei");
      assertThat(fare()).isEqualTo(first);
      assertThat(relay.fares("s003667", "s003565")).isEqualTo(reverse);
      assertThat(relay.notices()).isEqualTo(notices);
      assertThat(contracts.capture("odpt-once-db", relay::trains).value()).isEqualTo(board);
    }
    assertThat(server.count("Railway")).isOne();
    assertThat(server.count("RailwayFare")).isEqualTo(2);
    assertThat(server.count("TrainInformation")).isOne();
    assertThat(server.count("Train")).isOne();
  }

  @Test
  void localFareMakesOneRequestEvenWhenAStationHasSeveralCodes() {
    configure("local", "Toei");
    server.railway =
        server.railway.replace(
            "]}]",
            """
      ,{"odpt:index":3,"odpt:station":"odpt.Station:Toei.Shinjuku.C","odpt:stationTitle":{"ja":"瑞江"}}]}]
      """);
    server.body = FARE.replace("Shinjuku.B", "Shinjuku.C");
    assertThat(fare().items()).hasSize(1);
    assertThat(server.count("RailwayFare")).isOne();
    assertThat(
            server
                .requests
                .getLast()
                .contains(
                    "odpt:toStation=odpt.Station:Toei.Shinjuku.B,odpt.Station:Toei.Shinjuku.C"))
        .isTrue();
  }

  @Test
  void deletingOneRowAllowsImmediateRefreshInLocalMode() {
    configure("local", "Toei");
    fare();
    jdbc.update("delete from odpt_feeds where operator_id='Toei' and kind='FARES'");
    server.body = FARE.replace("198", "201");
    assertThat(fare().items().getFirst().ic()).isEqualTo(201);
    assertThat(server.count("Railway")).isOne();
    assertThat(server.count("RailwayFare")).isEqualTo(2);
  }

  @Test
  void onceDoesNotSaveFailuresAndRespectsPause() {
    configure("local", "Toei");
    server.body = OdptRelayTest.TRAIN;
    server.affected = uri -> uri.contains("/odpt:Train?");
    server.status = 500;
    assertThatThrownBy(relay::trains).isInstanceOf(ApiException.class);
    assertThat(count()).isOne();
    server.status = 200;
    time.set(NOW.plusMillis(59999));
    assertThatThrownBy(relay::trains).isInstanceOf(ApiException.class);
    time.set(NOW.plusSeconds(60));
    server.body = OdptRelayTest.TRAIN.replace("02:59:59", "03:00:59");
    assertThat(relay.trains().items()).hasSize(1);
    time.set(NOW.plusSeconds(90));
    assertThat(relay.trains().items()).hasSize(1);
    assertThat(server.count("Train")).isEqualTo(2);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "local"})
  void challengeEndsAtTokyoMidnightAndCleanupDeletesOnlyChallenge(String profile) {
    Instant end = Instant.parse("2027-03-12T15:00:00Z");
    time.set(end.minusMillis(1));
    var cleanup = configure(profile, "Toei,Keio");
    server.body = NOTICE.replace("2026-12-21T18:02:59Z", "2027-03-12T15:02:00Z");
    assertThat(relay.notices().items()).hasSize(2);
    server.body = FARE;
    assertThat(relay.fares("s003764", "s003791").items()).hasSize(1);
    server.body =
        OdptRelayTest.TRAIN.replace("2026-12-22T02:59:59+0900", time.instant().toString());
    assertThat(relay.trains().items()).hasSize(2);
    cleanup.run();
    assertThat(server.callsFor("Keio")).isEqualTo(4);
    assertThat(count()).isEqualTo(profile.isEmpty() ? 5 : 7);
    time.set(end);
    var notices = relay.notices();
    assertThat(notices.complete()).isTrue();
    assertThat(notices.source()).doesNotContain("京王電鉄");
    assertThat(notices.items()).extracting(OdptRelay.Notice::operator).containsExactly("Toei");
    assertThat(relay.trains().items())
        .extracting(TrainBoard.Train::operator)
        .containsExactly("Toei");
    assertThat(relay.fares("s003764", "s003791").items()).isEmpty();
    cleanup.run();
    assertThat(jdbc.queryForList("select distinct operator_id from odpt_feeds", String.class))
        .containsExactly("Toei");
    configure(profile, "Toei,Keio");
    assertThat(relay.notices().items()).hasSize(1);
    assertThat(server.callsFor("Keio")).isEqualTo(4);
  }

  @ParameterizedTest
  @ValueSource(strings = {"/odpt:Railway?", "/odpt:TrainInformation?"})
  void midnightDuringRequestStopsFurtherCallsAndExcludesLateResults(String path) {
    Instant end = Instant.parse("2027-03-12T15:00:00Z");
    time.set(end.minusSeconds(1));
    configure("local", "Toei,Keio");
    server.body = NOTICE.replace("2026-12-21T18:02:59Z", "2027-03-12T15:02:00Z");
    server.affected =
        uri -> {
          if (uri.contains("Keio") && uri.contains(path)) time.set(end);
          return false;
        };
    if (path.contains("Railway")) {
      server.body =
          OdptRelayTest.TRAIN.replace("2026-12-22T02:59:59+0900", time.instant().toString());
      assertThat(relay.trains().source()).doesNotContain("京王電鉄");
    } else {
      var result = relay.notices();
      assertThat(result.items()).extracting(OdptRelay.Notice::operator).containsExactly("Toei");
      assertThat(result.source()).doesNotContain("京王電鉄");
      assertThat(result.complete()).isTrue();
    }
    assertThat(server.callsFor("Keio")).isOne();
    assertThat(jdbc.queryForList("select kind from odpt_feeds where challenge=true", String.class))
        .doesNotContain("NOTICES");
  }

  @Test
  void customChallengeEndAppliesBeforeAnyLookup() {
    configure("local", "Toei,Keio", "road.odpt.challenge-until=2026-12-21");
    assertThat(relay.trains().source()).contains("東京都交通局").doesNotContain("京王電鉄");
    assertThat(server.callsFor("Keio")).isZero();
  }

  @Test
  void restartRestoresFaresMissesAndNoticesWithoutNetwork() throws IOException {
    var first = fare();
    assertThat(first.items()).hasSize(1);
    assertThat(relay.fares("s003667", "s003565").items()).isEmpty();
    server.body = NOTICE;
    var notices = relay.notices();
    assertThat(notices.items()).hasSize(1);
    assertThat(server.requests).hasSize(4);
    server.requests.clear();
    relay = restart("Toei");
    server.body = FARE;
    assertThat(fare()).isEqualTo(first);
    assertThat(relay.fares("s003667", "s003565").items()).isEmpty();
    server.body = NOTICE;
    assertThat(relay.notices()).isEqualTo(notices);
    assertThat(server.requests.size()).isZero();
    server.body = OdptRelayTest.TRAIN;
    assertThat(relay.trains().items()).hasSize(1);
    assertThat(server.count("Railway")).isZero();
    assertThat(server.count("Train")).isOne();
    assertThat(jdbc.queryForList("select payload from odpt_feeds", String.class))
        .hasSize(4)
        .allSatisfy(
            value ->
                assertThat(value)
                    .doesNotContain(
                        "discard", token, server.base(), "consumerKey", "stationTitle", "123T"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "local"})
  void simultaneousFareMissLoadsEachResourceOnce(String profile) throws Exception {
    configure(profile, "Toei");
    var barrier = new CyclicBarrier(12);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var calls =
          IntStream.range(0, 12)
              .mapToObj(
                  i ->
                      pool.submit(
                          () -> {
                            barrier.await(3, TimeUnit.SECONDS);
                            return fare();
                          }))
              .toList();
      for (var call : calls) assertThat(call.get(5, TimeUnit.SECONDS).items()).hasSize(1);
    }
    assertThat(server.count("Railway")).isOne();
    assertThat(server.count("RailwayFare")).isOne();
  }

  @Test
  void failurePausesAllPairsButOnlyTheFailedResourceAndOperator() throws IOException {
    relay = restart("Toei,Keio");
    server.affected = uri -> uri.contains("Toei") && uri.contains("RailwayFare");
    server.status = 500;
    assertThatThrownBy(this::fare).isInstanceOf(ApiException.class);
    time.set(NOW.plusMillis(29999));
    assertThatThrownBy(this::fare).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> relay.fares("s003667", "s003565")).isInstanceOf(ApiException.class);
    assertThat(server.count("RailwayFare")).isOne();
    assertThat(relay.fares("s003764", "s003791").items()).hasSize(1);
    server.body = NOTICE;
    assertThat(relay.notices().items()).hasSize(2);
    time.set(NOW.plusSeconds(30));
    server.status = 200;
    server.body = FARE;
    assertThat(fare().items()).hasSize(1);
    assertThat(server.count("RailwayFare")).isEqualTo(3);
  }

  @Test
  void emptyFareExpiresAfterOneDayEvenAfterRestart() throws IOException {
    server.body = "[]";
    assertThat(fare().items()).isEmpty();

    server.body = FARE;
    relay = restart("Toei");
    time.set(NOW.plus(Duration.ofDays(1)).minusMillis(1));
    assertThat(fare().items()).isEmpty();
    assertThat(server.count("RailwayFare")).isOne();

    time.set(NOW.plus(Duration.ofDays(1)));
    assertThat(fare().items()).hasSize(1);
    assertThat(server.count("RailwayFare")).isEqualTo(2);
  }

  @Test
  void staleFareKeepsSourceTimeAndStopsAtNinetyDaysEvenDuringPause(
      @Autowired QueryContracts contracts) throws Exception {
    var first = fare();
    assertThat(first.date()).isNotNull();
    time.set(NOW.plus(Duration.ofDays(90)).minusMillis(1));
    server.affected = uri -> uri.contains("RailwayFare");
    server.status = 503;
    relay = restart("Toei");
    assertThat(fare()).isEqualTo(first);
    assertThat(contracts.capture("odpt-relay-fares", this::fare).value()).isEqualTo(first);
    time.set(NOW.plus(Duration.ofDays(90)));
    assertThatThrownBy(this::fare).isInstanceOf(ApiException.class);
    assertThat(server.count("RailwayFare")).isEqualTo(2);
  }

  @Test
  void railwayRefreshAndStaleLimitAreIndependentOfPositions() throws IOException {
    server.body = "[]";
    relay.trains();
    server.affected = uri -> uri.contains("Railway?");
    server.status = 500;
    time.set(NOW.plus(Duration.ofDays(7)).minusMillis(1));
    relay.trains();
    assertThat(server.count("Railway")).isOne();
    time.set(NOW.plus(Duration.ofDays(7)));
    relay = restart("Toei");
    relay.trains();
    assertThat(server.count("Railway")).isEqualTo(2);
    time.set(NOW.plus(Duration.ofDays(90)).minusMillis(1));
    relay = restart("Toei");
    relay.trains();
    time.set(NOW.plus(Duration.ofDays(90)));
    relay = restart("Toei");
    assertThatThrownBy(relay::trains).isInstanceOf(ApiException.class);
  }

  @Test
  void expiredEmptyPairIsNotAStaleFare() {
    server.body = "[]";
    assertThat(fare().items()).isEmpty();
    server.status = 500;
    time.set(NOW.plusSeconds(86399));
    assertThat(fare().items()).isEmpty();
    time.set(NOW.plusSeconds(86400));
    assertThatThrownBy(this::fare).isInstanceOf(ApiException.class);
    assertThat(server.count("RailwayFare")).isEqualTo(2);
  }

  @ParameterizedTest
  @ValueSource(strings = {"not-json", "null", "[{}]", "[null]"})
  void unreadableRowsAreReplaced(String wrong) throws IOException {
    var first = fare();
    jdbc.update("update odpt_feeds set payload=? where operator_id='Toei'", wrong);
    relay = restart("Toei");
    assertThat(fare()).isEqualTo(first);
    relay = restart("Toei");
    assertThat(fare()).isEqualTo(first);
    assertThat(server.count("Railway")).isEqualTo(2);
    assertThat(server.count("RailwayFare")).isEqualTo(2);
  }

  @ParameterizedTest
  @ValueSource(ints = {30, 120, 240})
  void noticeUsesFrequencyWithTwoMinuteFloorAndNeverFallsBack(int frequency) throws IOException {
    server.body = NOTICE.replace("120", Integer.toString(frequency));
    var first = relay.notices();
    int ttl = Math.max(frequency, 120);
    relay = restart("Toei");
    server.status = 503;
    time.set(NOW.plusSeconds(ttl).minusMillis(1));
    if (ttl > 180) assertThat(relay.notices().items()).isEmpty();
    else assertThat(relay.notices()).isEqualTo(first);
    time.set(NOW.plusSeconds(ttl));
    assertThatThrownBy(relay::notices).isInstanceOf(ApiException.class);
    time.set(NOW.plusSeconds(ttl + 29));
    assertThatThrownBy(relay::notices).isInstanceOf(ApiException.class);
    assertThat(server.count("TrainInformation")).isEqualTo(2);
  }

  @Test
  void expiredNoticeAndPositionsCannotBeReused() {
    server.body = NOTICE.replace("18:02:59", "17:59:59");
    assertThat(relay.notices().items()).isEmpty();
    server.body = OdptRelayTest.TRAIN;
    assertThat(relay.trains().items()).hasSize(1);
    server.status = 500;
    time.set(NOW.plusSeconds(60));
    assertThatThrownBy(relay::trains).isInstanceOf(ApiException.class);
    assertThatThrownBy(relay::trains).isInstanceOf(ApiException.class);
    assertThat(server.count("Train")).isEqualTo(2);
  }

  @Test
  void sqlPerFareRequest(@Autowired QueryContracts contracts) throws Exception {
    var result = contracts.capture("odpt-fare-cold", this::fare).value();
    relay = restart("Toei");
    assertThat(contracts.capture("odpt-fare-db", this::fare).value()).isEqualTo(result);
    assertThat(contracts.capture("odpt-relay-fares", this::fare).value()).isEqualTo(result);
  }

  @Test
  void operatorAndChallengeRowsCanBeRemovedIndependently() throws IOException {
    relay = restart("Toei,Keio,Tobu");
    server.body = NOTICE;
    relay.trains();
    relay.notices();
    assertThat(jdbc.update("delete from odpt_feeds where operator_id='Keio'")).isEqualTo(2);
    assertThat(jdbc.update("delete from odpt_feeds where challenge=true")).isPositive();
    assertThat(jdbc.queryForList("select operator_id from odpt_feeds", String.class))
        .containsExactly("Toei", "Toei");
    server.requests.clear();
    relay = restart("Toei,Keio");
    relay.notices();
    assertThat(server.callsFor("Toei")).isZero();
    assertThat(server.callsFor("Keio")).isOne();
  }

  @Test
  void dailyCleanupPreservesFallbacksUntilRetentionEnds(@Autowired ScheduledTaskHolder tasks) {
    fare();
    relay.fares("s003667", "s003565");
    server.body = NOTICE;
    relay.notices();
    var task =
        tasks.getScheduledTasks().stream()
            .map(t -> t.getTask())
            .filter(job -> job.getRunnable().toString().contains(".odpt.FeedCleanup.run"))
            .findFirst()
            .orElseThrow();
    assertThat(((FixedDelayTask) task).getIntervalDuration()).isEqualTo(Duration.ofDays(1));
    time.set(NOW.plusSeconds(120));
    task.getRunnable().run();
    assertThat(count()).isEqualTo(3);
    time.set(NOW.plus(Duration.ofDays(1)));
    task.getRunnable().run();
    assertThat(count()).isEqualTo(2);
    time.set(NOW.plus(Duration.ofDays(90)).minusMillis(1));
    task.getRunnable().run();
    assertThat(count()).isEqualTo(2);
    time.set(NOW.plus(Duration.ofDays(90)));
    task.getRunnable().run();
    assertThat(count()).isZero();
    assertThat(server.requests.size()).isEqualTo(4);
  }

  @Test
  void corruptedNestedStationDataCannotBreakTheNextRequest() throws IOException {
    fare();
    jdbc.update(
        "update odpt_feeds set payload=? where operator_id='Toei' and kind='RAILWAYS'",
        """
        {"railways":{"odpt.Railway:Toei.Shinjuku":[null]},"ids":{}}
        """);
    relay = restart("Toei");
    server.body = OdptRelayTest.TRAIN;
    assertThat(relay.trains().items()).hasSize(1);
    assertThat(server.count("Railway")).isEqualTo(2);
  }

  @Test
  void positionExpiresWithinAFreshBatch() {
    server.body = OdptRelayTest.TRAIN.replace("02:59:59", "02:57:00");
    assertThat(relay.trains().items()).hasSize(1);
    time.set(NOW.plusSeconds(1));
    assertThat(relay.trains().items()).isEmpty();
    assertThat(server.count("Train")).isOne();
  }

  @Test
  void externalWaitHoldsNoConnection(@Autowired DataSource dataSource) throws Exception {
    var pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
    server.release = new CountDownLatch(1);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var call = executor.submit(this::fare);
      try {
        assertThat(server.entered.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(pool.getActiveConnections()).isZero();
      } finally {
        server.release.countDown();
      }
      assertThat(call.get(5, TimeUnit.SECONDS).items()).hasSize(1);
    }
  }

  @Test
  void evictedFareStillComesFromDatabase(@Autowired QueryContracts contracts) throws Exception {
    var original = fare();
    var stations =
        new ClassPathResource("flag-stations.tsv")
            .getContentAsString(StandardCharsets.UTF_8)
            .lines()
            .filter(line -> line.contains("8bc738b932") || line.contains("e36bb84da5"))
            .map(line -> line.split("\t")[0])
            .filter(id -> !id.equals("s003565"))
            .limit(24)
            .toList();
    assertThat(stations).hasSize(24);
    for (String from : stations) {
      for (String to : stations) {
        if (!from.equals(to)) relay.fares(from, to);
      }
    }
    assertThat(contracts.capture("odpt-fare-db", this::fare).value()).isEqualTo(original);
    assertThat(server.count("RailwayFare")).isOne();
  }

  @Test
  void expiredFareCanBeReplacedAfterThePause() throws IOException {
    var first = fare();
    time.set(NOW.plus(Duration.ofDays(30)));
    server.status = 503;
    server.affected = uri -> uri.contains("RailwayFare");
    assertThat(fare()).isEqualTo(first);
    time.set(time.instant().plusSeconds(30));
    server.status = 200;
    server.body = FARE.replace("198", "205");
    assertThat(fare().items().getFirst().ic()).isEqualTo(205);
    relay = restart("Toei");
    assertThat(fare().items().getFirst().ic()).isEqualTo(205);
    assertThat(server.count("RailwayFare")).isEqualTo(3);
  }

  @Test
  void onceReadsPreviousPayloadsWithoutNetwork() {
    configure("local", "Toei");
    server.body = OdptRelayTest.TRAIN;
    relay.trains();
    server.body = NOTICE;
    relay.notices();
    jdbc.update(
        "update odpt_feeds set payload=? where operator_id='Toei' and kind='NOTICES'",
        """
      [{"operator":"Toei","line":"8bc738b932","text":"以前","status":null,"dc:date":null}]
      """);
    jdbc.update(
        "update odpt_feeds set payload=? where operator_id='Toei' and kind='TRAINS'",
        """
      {"fetched":"2026-12-21T17:59:59Z","until":"2026-12-21T18:00:59Z","interval":30,"shinjuku":true,
      "items":[{"line":"8bc738b932","number":"old","from":"s003565","to":null,"destination":null,
      "kind":null,"operator":"Toei","sourceKind":"odptTrain","serviceDay":"2026-12-21",
      "positionAt":"2026-12-21T17:59:59Z","positionKind":"nearStation","delaySeconds":null,
      "delayScope":null,"delayAt":null,"validUntil":"2026-12-21T18:00:59Z","delay":null,"dc:date":"2026-12-21T17:59:59Z"}]}
      """);
    server.requests.clear();
    configure("local", "Toei");
    assertThat(relay.trains().items().getFirst().number()).isEqualTo("old");
    assertThat(relay.notices().items().getFirst().text()).isEqualTo("以前");
    assertThat(server.requests).isEmpty();
  }

  private int count() {
    return jdbc.queryForObject("select count(*) from odpt_feeds", Integer.class);
  }
}
