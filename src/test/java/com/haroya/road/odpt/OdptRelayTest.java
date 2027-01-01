package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.haroya.road.common.ApiException;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.TestClock;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class OdptRelayTest {
  static final Instant NOW = Instant.parse("2026-12-21T17:59:59Z");
  static final String TRAIN =
      """
    [{"odpt:railway":"odpt.Railway:Toei.Shinjuku","odpt:trainNumber":"123T",
      "odpt:fromStation":"odpt.Station:Toei.Shinjuku.A","odpt:toStation":"odpt.Station:Toei.Shinjuku.B",
      "odpt:destinationStation":["odpt.Station:Toei.Shinjuku.B"],"odpt:trainType":"odpt.TrainType:Toei.Local",
      "odpt:delay":0,"dc:date":"2026-12-22T02:59:59+0900"}]
    """;
  @Autowired TestClock time;
  @Autowired FeedStore store;
  @Autowired FeedPolicy policy;
  @Autowired JdbcTemplate jdbc;
  final JsonMapper mapper = JsonMapper.builder().build();
  final String key = randomKey();
  FakeOdpt server;
  OdptRelay relay;

  static String randomKey() {
    return UUID.randomUUID().toString().replace("-", "");
  }

  @BeforeEach
  void start() throws IOException {
    time.set(NOW);
    server = new FakeOdpt();
    relay = create(new OdptTokens(key, "", ""), "Toei", 3000);
  }

  private OdptRelay create(OdptTokens tokens, String operators, int timeout) throws IOException {
    return new OdptRelay(
        time.withZone(ZoneOffset.UTC),
        new OdptClient(
            mapper,
            server.base() + "/public",
            server.base() + "/challenge",
            Duration.ofMillis(timeout)),
        store,
        tokens,
        Operator.select(mapper, operators, ""),
        policy);
  }

  @AfterEach
  void stop() {
    server.close();
    jdbc.update(
        "delete from odpt_feeds where operator_id in ('Toei','Keio','Tobu','JR-East','TokyoMetro','YokohamaMunicipal','Keikyu','Seibu')");
  }

  @ParameterizedTest
  @CsvSource({"02:59:59+0900, 2026-12-21", "03:00:00+09:00, 2026-12-22"})
  void trainsAndTimetablesChangeDayAtThreeInTokyo(String reported, String day) {
    var at = NOW.plusSeconds(1);
    time.set(at);
    server.body = TRAIN.replace("02:59:59+0900", reported);

    var train = relay.trains().items().getFirst();
    assertThat(train.serviceDay()).isEqualTo(day);
    assertThat(ServiceDay.at(train.positionAt()).date()).hasToString(day);
  }

  @Test
  void trainBoardMatchesRideDecoderAndRefreshesAtSixtySeconds() {
    assertThat(server.requests).isEmpty();
    server.body = TRAIN;
    JsonNode board = mapper.valueToTree(relay.trains());
    assertThat(board.path("schemaVersion").asInt()).isEqualTo(2);
    assertThat(board.path("scope").asString()).isEqualTo("all");
    assertThat(board.path("complete").asBoolean()).isTrue();
    assertThat(board.path("missing").toString()).isEqualTo("[]");
    assertThat(board.path("effectiveIntervalSec").asInt()).isEqualTo(60);
    assertThat(board.path("asOf").asString()).isEqualTo(NOW.toString());
    assertThat(board.at("/allowedLines/0").asString()).isEqualTo("8bc738b932");
    assertThat(board.path("source").asString()).contains("東京都交通局", "CC BY 4.0", "ODPT");
    assertThat(board.at("/items/0"))
        .isEqualTo(
            mapper.readTree(
                """
      {"line":"8bc738b932","number":"123T","from":"s003565","to":"s003667",
       "destination":"s003667","kind":"各停","operator":"Toei","sourceKind":"odptTrain",
       "serviceDay":"2026-12-21","positionAt":"2026-12-21T17:59:59Z","positionKind":"between",
       "delaySeconds":0,"delayScope":"run","delayAt":"2026-12-21T17:59:59Z",
       "validUntil":"2026-12-21T18:02:59Z","dc:date":"2026-12-21T17:59:59Z","delay":0,
       "railway":"odpt.Railway:Toei.Shinjuku","railDirection":null,"viaRailway":[],
       "carComposition":null,"trainType":"odpt.TrainType:Toei.Local","providerValidUntil":null}
      """));
    time.set(NOW.plusMillis(59999));
    relay.trains();
    assertThat(server.count("Train")).isOne();
    time.set(NOW.plusSeconds(60));
    relay.trains();
    assertThat(server.count("Train")).isEqualTo(2);
    assertThat(server.count("Railway")).isOne();
    assertThat(
            server.requests.stream()
                .allMatch(
                    u ->
                        u.contains("/public/odpt:")
                            && u.contains("odpt:operator=odpt.Operator:Toei")
                            && u.contains("acl:consumerKey=" + key)))
        .isTrue();
  }

  @Test
  void reportsArrivingFortyThreeSecondsLateStayVisibleForFiveMinutes() throws IOException {
    var jr = create(new OdptTokens("", key, ""), "JR-East", 3000);
    server.railway =
        server
            .railway
            .replace("Toei.Shinjuku", "JR-East.SobuRapid")
            .replace("odpt.Operator:Toei", "odpt.Operator:JR-East")
            .replace("篠崎", "津田沼")
            .replace("瑞江", "稲毛");
    for (int second = 0; second < 300; second++) {
      var fetched = NOW.plusSeconds(second / 60 * 60);
      var reported = fetched.minusSeconds(43);
      time.set(NOW.plusSeconds(second));
      if (second % 60 == 0) {
        server.body =
            TRAIN
                .replace("Toei.Shinjuku", "JR-East.SobuRapid")
                .replace("2026-12-22T02:59:59+0900", reported.toString())
                .replace("\"odpt:delay\":0", "\"dct:valid\":\"" + reported.plusSeconds(300) + "\"");
      }
      var board = jr.trains();
      assertThat(board.items()).as("second %d", second).hasSize(1);
      assertThat(board.items().getFirst().positionAt()).isEqualTo(reported);
    }
    assertThat(server.count("Train")).isEqualTo(5);
    time.set(NOW.plusSeconds(360));
    assertThat(server.count("Train")).isEqualTo(5);
  }

  @Test
  void nextUpdateIsFixedOnCacheHitsAndAdvancesOnlyWhenFetched() {
    server.body = TRAIN;
    var first = mapper.valueToTree(relay.trains()).path("nextUpdateAt").asString();
    assertThat(first).isEqualTo(NOW.plusSeconds(60).toString());
    time.set(NOW.plusSeconds(59));
    assertThat(mapper.valueToTree(relay.trains()).path("nextUpdateAt").asString()).isEqualTo(first);
    time.set(NOW.plusSeconds(75));
    assertThat(server.count("Train")).isOne();
    assertThat(mapper.valueToTree(relay.trains()).path("nextUpdateAt").asString())
        .isEqualTo(NOW.plusSeconds(135).toString());
  }

  @Test
  void noticesAdvertiseRefreshEvenWhenAllItemsHaveExpired() throws IOException {
    var both = create(new OdptTokens(key, "", ""), "YokohamaMunicipal,Toei", 3000);
    server.body =
        """
       [{"odpt:operator":"odpt.Operator:YokohamaMunicipal","odpt:trainInformationText":{"ja":"試験"},
       "dct:valid":"2026-12-21T18:00:00Z","odpt:frequency":240},
       {"odpt:operator":"odpt.Operator:Toei","odpt:trainInformationText":{"ja":"試験"},
       "dct:valid":"2026-12-21T18:00:00Z","odpt:frequency":180}]
       """;
    var first = both.notices();
    assertThat(first.items()).hasSize(2);
    time.set(NOW.plusSeconds(1));
    var cached = both.notices();
    assertThat(cached.items()).isEmpty();
    assertThat(mapper.valueToTree(first).path("nextUpdateAt").asString())
        .isEqualTo(NOW.plusSeconds(180).toString());
    assertThat(mapper.valueToTree(cached).path("nextUpdateAt").asString())
        .isEqualTo(NOW.plusSeconds(180).toString());
    assertThat(server.count("TrainInformation")).isEqualTo(2);
  }

  @Test
  void noInventedDelayAndNoUnknownTrack() {
    server.body =
        TRAIN
            .replace("\"odpt:delay\":0,", "")
            .replace("\"odpt:toStation\":\"odpt.Station:Toei.Shinjuku.B\",", "");
    JsonNode row = mapper.valueToTree(relay.trains()).at("/items/0");
    assertThat(row.path("positionKind").asString()).isEqualTo("nearStation");
    assertThat(row.hasNonNull("delaySeconds")).isFalse();
    time.set(NOW.plusSeconds(60));
    server.body = TRAIN.replace("Shinjuku.B", "Shinjuku.C");
    assertThat(relay.trains().items()).isEmpty();
  }

  @Test
  void frequencyAndEarlierValidityLimitCacheSeparately() {
    server.body =
        TRAIN.replace(
            "\"odpt:delay\":0", "\"odpt:frequency\":45,\"dc:valid\":\"2026-12-21T18:00:19Z\"");
    var result = relay.trains();
    assertThat(result.validUntil()).isEqualTo(NOW.plusSeconds(20));
    time.set(NOW.plusSeconds(19));
    relay.trains();
    assertThat(server.count("Train")).isOne();
    time.set(NOW.plusSeconds(20));
    assertThat(relay.trains().items()).isEmpty();
    assertThat(server.count("Train")).isOne();
    time.set(NOW.plusSeconds(60));
    server.body =
        TRAIN.replace("02:59:59", "03:00:59").replace("\"odpt:delay\":0", "\"odpt:frequency\":90");
    assertThat(relay.trains().effectiveIntervalSec()).isEqualTo(90);
    time.set(NOW.plusSeconds(149));
    relay.trains();
    assertThat(server.count("Train")).isEqualTo(2);
    time.set(NOW.plusSeconds(150));
    relay.trains();
    assertThat(server.count("Train")).isEqualTo(3);
  }

  @Test
  void companyNoticesAreNullableAndUnknownLinesStayUnmapped() throws IOException {
    var both = create(new OdptTokens("", key, ""), "Keikyu,Seibu", 3000);
    server.body =
        """
      [{"odpt:trainInformationText":{"ja":"全線"},"dct:valid":"2026-12-21T18:00:09Z"},
      {"odpt:railway":"unknown","odpt:trainInformationText":{"ja":"不明"}}]
      """;
    var result = both.notices();
    assertThat(result.items())
        .hasSize(2)
        .allSatisfy(
            item -> {
              assertThat(item.line()).isNull();
              assertThat(mapper.valueToTree(item).path("scope").asString()).isEqualTo("operator");
            });
    time.set(NOW.plusSeconds(10));
    assertThat(both.notices().items()).isEmpty();
    assertThat(server.count("TrainInformation")).isEqualTo(2);
  }

  @Test
  void jrInformationIsQueriedAndValidatedUnderItsOwnName() throws IOException {
    var jr = create(new OdptTokens("", key, ""), "JR-East", 3000);
    server.body =
        """
      [{"odpt:operator":"odpt.Operator:jre-is","odpt:railway":"odpt.Railway:JR-East.Joetsu",
       "odpt:trainInformationText":{"ja":"平常運転"}},
       {"odpt:operator":"odpt.Operator:jre-is","odpt:railway":"odpt.Railway:JR-East.Joetsu",
       "odpt:trainInformationText":{"ja":"試験"},"odpt:trainInformationStatus":{"ja":"遅延"},
       "odpt:trainInformationCause":{"ja":"雨"},"odpt:trainInformationRange":{"ja":"一部"},
       "odpt:stationFrom":"A","odpt:stationTo":"B","odpt:timeOfOrigin":"2026-12-21T17:00:00Z"},
       {"odpt:operator":"odpt.Operator:jre-is","odpt:railway":"odpt.Railway:JR-East.Joetsu",
       "odpt:trainInformationText":{"ja":"試験"},"odpt:trainInformationStatus":{"ja":"運転見合わせ"}},
       {"odpt:operator":"odpt.Operator:jre-is","odpt:railway":"odpt.Railway:JR-East.Joetsu",
       "odpt:trainInformationText":{"ja":"試験"},"odpt:trainInformationStatus":{"ja":"お知らせ"}},
       {"odpt:operator":"odpt.Operator:JR-East","odpt:trainInformationText":{"ja":"無効"}},
       {"odpt:operator":"odpt.Operator:jre-is","odpt:railway":"odpt.Railway:JR-East.Unknown",
       "odpt:trainInformationText":{"ja":"不明"}}]
      """;
    var result = jr.notices();
    assertThat(server.callsFor("jre-is")).isOne();
    assertThat(result.items())
        .extracting(OdptRelay.Notice::status)
        .containsExactly(null, "遅延", "運転見合わせ", "お知らせ");
    assertThat(mapper.valueToTree(result).at("/items/0/category").asString()).isEqualTo("normal");
    var row = mapper.valueToTree(result).at("/items/1");
    assertThat(row.path("operator").asString()).isEqualTo("JR-East");
    assertThat(row.path("line").asString()).isEqualTo("b8fbae068d");
    assertThat(row.path("cause").asString()).isEqualTo("雨");
    assertThat(row.path("range").asString()).isEqualTo("一部");
    assertThat(row.path("stationFrom").asString()).isEqualTo("A");
    assertThat(row.path("stationTo").asString()).isEqualTo("B");
    assertThat(row.path("timeOfOrigin").asString()).isEqualTo("2026-12-21T17:00:00Z");
  }

  @Test
  void disruptionToldByAThroughPartnerIsServedForTheOtherLineToo() throws IOException {
    server.body =
        """
      [{"odpt:railway":"odpt.Railway:TokyoMetro.Chiyoda","odpt:trainInformationStatus":{"ja":"ダイヤ乱れ"},
        "odpt:trainInformationText":{"ja":"小田急小田原線 和泉多摩川～登戸駅間で架線に支障物のため、ダイヤが乱れています。"}}]
      """;
    var metro = create(new OdptTokens(key, "", ""), "TokyoMetro,Odakyu", 3000);

    assertThat(metro.notices().items())
        .extracting(OdptRelay.Notice::operator, OdptRelay.Notice::line)
        .containsExactly(tuple("TokyoMetro", "bdff6bc322"), tuple("TokyoMetro", "655f3e84e3"));
    assertThat(metro.notices().items()).hasSize(2);
    assertThat(server.count("TrainInformation")).isOne();
  }

  @Test
  void noticesUseJapaneseAndNeverRefreshExpiredStateOnFailure() {
    server.body =
        """
      [{"odpt:railway":"odpt.Railway:Toei.Shinjuku","odpt:trainInformationText":{"ja":"試験","en":"Test"},
        "odpt:trainInformationStatus":{"ja":"遅延"},"dc:date":"2026-12-22T02:59:59+09:00"}]
      """;
    JsonNode notice = mapper.valueToTree(relay.notices()).at("/items/0");
    assertThat(notice.path("line").asString()).isEqualTo("8bc738b932");
    assertThat(notice.path("text").asString()).isEqualTo("試験");
    assertThat(notice.path("status").asString()).isEqualTo("遅延");
    assertThat(notice.path("dc:date").asString()).isEqualTo(NOW.toString());
    server.status = 500;
    time.set(NOW.plusSeconds(119));
    relay.notices();
    time.set(NOW.plusSeconds(120));
    unavailable(relay::notices);
    assertThat(server.count("TrainInformation")).isEqualTo(2);
  }

  @Test
  void directionalFareUsesStationUrisAndLastsAWeek() {
    server.body =
        """
      [{"odpt:fromStation":"odpt.Station:Toei.Shinjuku.A","odpt:toStation":"odpt.Station:Toei.Shinjuku.B",
        "odpt:ticketFare":200,"odpt:icCardFare":198}]
      """;
    var result = relay.fares("s003565", "s003667");
    assertThat(result.complete()).isTrue();
    var fare = result.items().getFirst();
    assertThat(fare.owner()).isEqualTo("都営");
    assertThat(fare.ticket()).isEqualTo(200);
    assertThat(fare.ic()).isEqualTo(198);
    assertThat(fare.fetchedAt()).isEqualTo(NOW.truncatedTo(ChronoUnit.SECONDS));
    assertThat(
            server.requests.stream()
                .anyMatch(
                    u ->
                        u.contains("odpt:fromStation=odpt.Station:Toei.Shinjuku.A")
                            && u.contains("odpt:toStation=odpt.Station:Toei.Shinjuku.B")))
        .isTrue();
    assertThat(relay.fares("s003667", "s003565").items()).isEmpty();
    time.set(NOW.plus(Duration.ofDays(7)).minusMillis(1));
    relay.fares("s003565", "s003667");
    assertThat(server.count("RailwayFare")).isEqualTo(2);
    time.set(NOW.plus(Duration.ofDays(7)));
    assertThat(relay.fares("s003565", "s003667").items().getFirst().fetchedAt())
        .isEqualTo(NOW.plus(Duration.ofDays(7)).truncatedTo(ChronoUnit.SECONDS));
    assertThat(server.count("RailwayFare")).isEqualTo(3);
  }

  @Test
  void unknownStationsDoNotGenerateTraffic() {
    assertThat(relay.fares("x", "s003667").items()).isEmpty();
    assertThat(relay.fares("s003565", "s003565").items()).isEmpty();
    assertThat(server.requests).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {401, 403, 500, 302})
  void rejectsUpstreamWithoutLeakingAndRetriesWhenEligible(int status, CapturedOutput output) {
    server.status = status;
    server.body = key;
    unavailable(relay::trains);
    server.status = 200;
    server.body = TRAIN;
    if (status == 401 || status == 403) {
      time.set(NOW.plusMillis(3599999));
      unavailable(relay::trains);
      assertThat(server.requests.size()).isOne();
      time.set(NOW.plusSeconds(3600));
    } else time.set(NOW.plusSeconds(30));
    assertThat(mapper.writeValueAsString(relay.trains()).contains(key)).isFalse();
    assertThat(output.getAll().contains(key)).isFalse();
  }

  @Test
  void invalidOrReflectedBodyIsNotExposed(CapturedOutput output) {
    for (String bad : new String[] {key, "{}", "[null]", TRAIN.replace("123T", key)}) {
      time.set(time.instant().plusSeconds(60));
      server.body = bad;
      unavailable(relay::trains);
    }
    assertThat(output.getAll().contains(key)).isFalse();
  }

  @Test
  void readTimeoutIsSanitized(CapturedOutput output) throws IOException {
    server.release = new CountDownLatch(1);
    var shortWait = create(new OdptTokens(key, "", ""), "Toei", 150);
    unavailable(shortWait::trains);
    assertThat(server.entered.getCount()).isZero();
    assertThat(output.getAll().contains(key)).isFalse();
  }

  @Test
  void concurrentRequestsShareOneFetch() throws Exception {
    server.body = TRAIN;
    server.release = new CountDownLatch(1);
    var barrier = new CyclicBarrier(12);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var tasks =
          IntStream.range(0, 12)
              .mapToObj(
                  i ->
                      executor.submit(
                          () -> {
                            barrier.await(3, TimeUnit.SECONDS);
                            return relay.trains();
                          }))
              .toList();
      assertThat(server.entered.await(3, TimeUnit.SECONDS)).isTrue();
      server.release.countDown();
      for (var task : tasks) assertThat(task.get(4, TimeUnit.SECONDS).items()).hasSize(1);
    }
    assertThat(server.count("Railway")).isOne();
    assertThat(server.count("Train")).isOne();
  }

  @Test
  void standardFileChangesAndDenialsAreVisible(@TempDir Path dir) throws IOException {
    var standard = dir.resolve("ordinary");
    var challenge = dir.resolve("challenge");
    var tokens = new OdptTokens(key, key, standard.toString(), challenge.toString());
    var both = create(tokens, "Toei,Keio", 3000);
    assertThat(tokens.standard().name()).isEqualTo("MISSING");
    assertThat(tokens.challenge().name()).isEqualTo("MISSING");
    unavailable(both::trains);
    Files.writeString(standard, key);
    Files.writeString(challenge, randomKey());
    server.status = 403;
    unavailable(both::trains);
    assertThat(tokens.standard().name()).isEqualTo("REJECTED");
    assertThat(tokens.challenge().name()).isEqualTo("REJECTED");
    Files.writeString(standard, randomKey());
    assertThat(tokens.standard().name()).isEqualTo("PRESENT");
    assertThat(tokens.challenge().name()).isEqualTo("REJECTED");
    server.status = 200;
    server.body = TRAIN;
    assertThat(both.trains().items()).hasSize(1);
    Files.delete(standard);
    assertThat(tokens.standard().name()).isEqualTo("MISSING");
    unavailable(both::trains);
  }

  @Test
  void fileArrivalReplacementAndRemovalChangeAccessImmediately(
      @TempDir Path dir, CapturedOutput output) throws IOException {
    Path file = dir.resolve("challenge");
    var challenge = create(new OdptTokens("", "", file.toString()), "Keio", 3000);
    unavailable(challenge::trains);
    Files.writeString(file, "?");
    unavailable(challenge::trains);
    assertThat(server.requests).isEmpty();
    Files.writeString(file, key + "\n");
    challenge.trains();
    challenge.trains();
    assertThat(server.count("Train")).isOne();
    var stamp = Files.getLastModifiedTime(file);
    String replacement = randomKey();
    Files.writeString(file, replacement + "\n");
    Files.setLastModifiedTime(file, stamp);
    challenge.trains();
    assertThat(server.count("Train")).isEqualTo(2);
    assertThat(server.requests.getLast().contains("acl:consumerKey=" + replacement)).isTrue();
    assertThat(
            server.requests.stream()
                .allMatch(u -> u.contains("/challenge/") && u.contains("odpt.Operator:Keio")))
        .isTrue();
    Files.delete(file);
    unavailable(challenge::trains);
    assertThat(output.getAll().contains(key) || output.getAll().contains(replacement)).isFalse();
  }

  @Test
  void touchingFileRechecksUnchangedCredentialOnlyOnDemand(@TempDir Path dir) throws IOException {
    var file = Files.writeString(dir.resolve("challenge"), key);
    var challenge = create(new OdptTokens("", "", file.toString()), "Keio", 3000);
    server.status = 401;
    unavailable(challenge::trains);
    server.status = 200;
    server.body = TRAIN;
    unavailable(challenge::trains);
    Files.setLastModifiedTime(
        file, FileTime.fromMillis(Files.getLastModifiedTime(file).toMillis() + 2000));
    assertThat(server.callsFor("Keio")).isOne();
    assertThat(challenge.trains().items())
        .extracting(TrainBoard.Train::operator)
        .containsExactly("Keio");
  }

  @Test
  void independentCredentialsForBothHosts() throws IOException {
    var other = randomKey();
    var both = create(new OdptTokens(key, other, ""), "Toei,Keio", 3000);
    both.trains();
    assertThat(
            server.requests.stream()
                .allMatch(
                    u ->
                        u.contains(
                            "acl:consumerKey=" + (u.startsWith("/challenge/") ? other : key))))
        .isTrue();
    assertThat(server.count("Train")).isEqualTo(2);
  }

  @Test
  void selectsOnlyEnabledChallengeProviders() throws IOException {
    var enabled =
        new OdptRelay(
            time.withZone(ZoneOffset.UTC),
            new OdptClient(
                mapper,
                server.base() + "/public",
                server.base() + "/challenge",
                Duration.ofSeconds(3)),
            store,
            new OdptTokens("", key, ""),
            Operator.select(mapper, "", "JR-East,Tobu"),
            policy);
    enabled.trains();
    enabled.notices();
    assertThat(server.count("Train")).isEqualTo(2);
    assertThat(server.count("TrainInformation")).isEqualTo(2);
    assertThat(server.requests.stream().allMatch(u -> u.startsWith("/challenge/"))).isTrue();
  }

  @Test
  void rejectsExpiredValidityAndInvalidTimestamp() {
    server.body = TRAIN.replace("\"odpt:delay\":0", "\"dc:valid\":\"2026-12-21T17:59:59Z\"");
    assertThat(relay.trains().items()).isEmpty();
    time.set(NOW.plusSeconds(60));
    server.body = TRAIN.replace("2026-12-22T02:59:59+0900", "invalid");
    assertThat(relay.trains().items()).isEmpty();
    time.set(NOW.plusSeconds(120));
    server.body = TRAIN.replace("02:59:59", "03:01:00");
    assertThat(relay.trains().items().getFirst().serviceDay()).isEqualTo("2026-12-22");
  }

  @Test
  void noIcFareCannotBeEstimatedFromTicketPrice() {
    server.body =
        """
    [{"odpt:fromStation":"odpt.Station:Toei.Shinjuku.A","odpt:toStation":"odpt.Station:Toei.Shinjuku.B",
      "odpt:ticketFare":200}]
    """;
    assertThat(relay.fares("s003565", "s003667").items()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {401, 403})
  void denialSuppressesOnlyAffectedOperatorUntilNextHourlyRequest(int status) throws IOException {
    var both = create(new OdptTokens(key, randomKey(), ""), "Toei,Keio,Tobu", 3000);
    server.body = TRAIN;
    server.affected = u -> u.contains("odpt.Operator:Keio") && u.contains("/odpt:Train?");
    server.status = status;
    var available = both.trains();
    assertThat(available.items()).extracting(TrainBoard.Train::operator).containsExactly("Toei");
    assertThat(available.source()).contains("東京都交通局", "東武鉄道").doesNotContain("京王電鉄");
    assertThat(server.callsFor("Keio")).isEqualTo(2);
    server.status = 200;
    time.set(NOW.plusMillis(3599999));
    server.body = TRAIN.replace("02:59:59", "03:59:58");
    assertThat(both.trains().source()).doesNotContain("京王電鉄");
    assertThat(both.notices().source()).doesNotContain("京王電鉄");
    unavailable(() -> both.fares("s003764", "s003791"));
    time.set(NOW.plusSeconds(3600));
    assertThat(server.callsFor("Keio")).isEqualTo(2);
    var restored = both.trains();
    assertThat(restored.items())
        .extracting(TrainBoard.Train::operator)
        .containsExactly("Toei", "Keio");
    assertThat(restored.source()).contains("京王電鉄");
  }

  @Test
  void deniedPublicOperatorDoesNotDisableOthersWithSameToken() throws IOException {
    var both = create(new OdptTokens(key, "", ""), "Toei,YokohamaMunicipal", 3000);
    server.status = 403;
    server.affected = u -> u.contains("odpt.Operator:Toei");
    var board = both.trains();
    assertThat(board.allowedLines()).isEmpty();
    assertThat(board.source()).contains("横浜市交通局").doesNotContain("東京都交通局");
    assertThat(both.notices().source()).doesNotContain("東京都交通局");
    assertThat(server.callsFor("Toei")).isOne();
  }

  @ParameterizedTest
  @ValueSource(ints = {401, 403, 500})
  void failedOperatorStillDeliversOtherNoticesDuringPause(int status) throws IOException {
    var both = create(new OdptTokens(key, randomKey(), ""), "Toei,Keio", 3000);
    server.affected =
        u -> u.contains("odpt.Operator:Keio") && u.contains("/odpt:TrainInformation?");
    server.status = status;
    server.body =
        """
      [{"odpt:railway":"odpt.Railway:Toei.Shinjuku","odpt:trainInformationText":{"ja":"試験"}}]
      """;
    var result = both.notices();
    assertThat(result.complete()).isFalse();
    assertThat(both.notices().complete()).isFalse();
    assertThat(mapper.valueToTree(both.notices()).path("missing").toString())
        .isEqualTo("[\"Keio\"]");
    assertThat(server.count("TrainInformation")).isEqualTo(2);
    assertThat(result.items()).extracting(OdptRelay.Notice::operator).containsExactly("Toei");
    assertThat(result.source()).doesNotContain("京王電鉄");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void transientFailureReturnsRemainingTrainsAndIncompleteNotices(boolean timeout)
      throws IOException {
    var both = create(new OdptTokens(key, randomKey(), ""), "Toei,Keio", timeout ? 400 : 3000);
    server.body = TRAIN;
    server.affected = u -> u.contains("odpt.Operator:Keio");
    if (timeout) server.release = new CountDownLatch(1);
    else server.status = 500;
    var board = both.trains();
    assertThat(board.items()).extracting(TrainBoard.Train::operator).containsExactly("Toei");
    assertThat(board.allowedLines()).containsExactly("8bc738b932");
    assertThat(board.source()).doesNotContain("京王電鉄");
    assertThat(board.complete()).isTrue();
    assertThat(mapper.valueToTree(board).path("missing").toString()).isEqualTo("[\"Keio\"]");
    var notices = both.notices();
    assertThat(notices.complete()).isFalse();
    assertThat(notices.source()).contains("東京都交通局").doesNotContain("京王電鉄");
    unavailable(() -> both.fares("s003764", "s003791"));
    server.status = 200;
    server.release.countDown();
    time.set(NOW.plusSeconds(120));
    server.body = TRAIN.replace("02:59:59", "03:01:59");
    assertThat(both.trains().items())
        .extracting(TrainBoard.Train::operator)
        .containsExactly("Toei", "Keio");
    assertThat(both.notices().source()).contains("京王電鉄");
    assertThat(both.notices().complete()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(ints = {403, 500})
  void allTrainProvidersFailingCannotProduceAnEmptyBoard(int status) throws IOException {
    var both = create(new OdptTokens(key, randomKey(), ""), "Toei,Keio", 3000);
    server.status = status;
    unavailable(both::trains);
    unavailable(both::notices);
    server.status = 200;
    if (status == 403) {
      unavailable(both::trains);
      time.set(NOW.plusSeconds(3600));
    } else time.set(NOW.plusSeconds(30));
    assertThat(server.count("Railway")).isEqualTo(2);
    server.body = TRAIN.replace("2026-12-22T02:59:59+0900", time.instant().toString());
    assertThat(both.trains().items()).hasSize(2);
  }

  @Test
  void sharedFarePairSkipsDeniedOperatorButKeepsTransientErrorsRetryable() throws IOException {
    var both = create(new OdptTokens(key, "", ""), "Toei,TokyoMetro", 3000);
    server.railway = server.railway.replace("篠崎", "新宿").replace("瑞江", "新宿三丁目");
    server.body =
        """
      [{"odpt:fromStation":"odpt.Station:Toei.Shinjuku.A","odpt:toStation":"odpt.Station:Toei.Shinjuku.B",
        "odpt:ticketFare":200,"odpt:icCardFare":198}]
      """;
    server.affected = u -> u.contains("odpt.Operator:TokyoMetro");
    server.status = 500;
    var partial = both.fares("s003700", "s003689");
    assertThat(partial.complete()).isFalse();
    assertThat(mapper.valueToTree(partial).path("missing").toString())
        .isEqualTo("[\"TokyoMetro\"]");
    time.set(NOW.plusSeconds(30));
    server.status = 403;
    var result = both.fares("s003700", "s003689");
    assertThat(result.items()).extracting(OdptRelay.Fare::operator).containsExactly("Toei");
    assertThat(result.source()).doesNotContain("東京地下鉄");
    assertThat(mapper.valueToTree(result).path("missing").toString()).isEqualTo("[\"TokyoMetro\"]");
    assertThat(server.callsFor("TokyoMetro")).isEqualTo(2);
    assertThat(server.count("RailwayFare")).isOne();
  }

  @Test
  void denialExpiresEvenForCachedFares() throws IOException {
    var challenge = create(new OdptTokens("", key, ""), "Keio", 3000);
    server.body =
        """
      [{"odpt:fromStation":"odpt.Station:Keio.Keio.A","odpt:toStation":"odpt.Station:Keio.Keio.B",
      "odpt:ticketFare":200,"odpt:icCardFare":198}]
      """;
    assertThat(challenge.fares("s003764", "s003791").items()).hasSize(1);
    server.status = 403;
    unavailable(challenge::notices);
    unavailable(() -> challenge.fares("s003764", "s003791"));
    time.set(NOW.plusSeconds(3600));
    unavailable(() -> challenge.fares("s003764", "s003791"));
    assertThat(server.callsFor("Keio")).isEqualTo(4);
  }

  @Test
  void oversizedOrTruncatedInputIsUnavailable() {
    server.body = "[" + "{},".repeat(5000) + "{}]";
    unavailable(relay::trains);
    time.set(NOW.plusSeconds(60));
    server.body = "[]{}";
    unavailable(relay::trains);
  }

  @Test
  void usesExplicitValidityWhenFrequencyIsAbsent() {
    server.body = TRAIN.replace("\"odpt:delay\":0", "\"dc:valid\":\"2026-12-21T18:00:49Z\"");
    assertThat(relay.trains().effectiveIntervalSec()).isEqualTo(60);
    time.set(NOW.plusSeconds(49));
    relay.trains();
    assertThat(server.count("Train")).isOne();
    time.set(NOW.plusSeconds(50));
    assertThat(relay.trains().items()).isEmpty();
    time.set(NOW.plusSeconds(60));
    server.body = "[]";
    relay.trains();
    assertThat(server.count("Train")).isEqualTo(2);
  }

  @Test
  void knownPairRequiresItsOwnCredential() throws IOException {
    var challenge = create(new OdptTokens("", key, ""), "Toei,Keio", 3000);
    unavailable(() -> challenge.fares("s003565", "s003667"));
    assertThat(server.requests).isEmpty();
  }

  @Test
  void concurrentFailureIsSharedAndNextAttemptCanRecover() throws Exception {
    server.status = 500;
    server.release = new CountDownLatch(1);
    Runnable request = () -> unavailable(relay::trains);
    var first = new FutureTask<Void>(request, null);
    Thread.ofPlatform().start(first);
    assertThat(server.entered.await(3, TimeUnit.SECONDS)).isTrue();
    var other = new FutureTask<Void>(request, null);
    Thread follower = Thread.ofPlatform().start(other);
    try {
      Awaitility.await()
          .atMost(Duration.ofSeconds(2))
          .until(() -> follower.getState() == Thread.State.WAITING);
    } finally {
      server.release.countDown();
      first.get(4, TimeUnit.SECONDS);
    }
    other.get(4, TimeUnit.SECONDS);
    assertThat(server.count("Railway")).isOne();
    server.status = 200;
    server.body = TRAIN;
    time.set(NOW.plusMillis(29999));
    unavailable(relay::trains);
    assertThat(server.count("Railway")).isOne();
    time.set(NOW.plusSeconds(30));
    assertThat(relay.trains().items()).hasSize(1);
  }

  private static void unavailable(Runnable call) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            ApiException.class,
            e -> {
              assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
              assertThat(e.details()).isEmpty();
            })
        .hasMessage("odpt_unavailable")
        .hasNoCause();
  }
}
