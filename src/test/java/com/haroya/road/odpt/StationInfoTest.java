package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class StationInfoTest {
  static final String NOW = "2026-12-21T15:04:00Z";
  static final String CODE = "odpt.Station:Odakyu.Odawara.Test";
  static final String STATION =
      """
      {"@type":"odpt:Station","odpt:operator":"odpt.Operator:Odakyu",
       "dc:date":"2026-10-01T00:00:00Z","owl:sameAs":"odpt.Station:Odakyu.Odawara.Test",
       "dc:title":"町田","odpt:railway":"odpt.Railway:Odakyu.Odawara",
       "geo:lat":35.5427,"geo:long":139.4458,"odpt:exit":["ug.Poi:North"]}
      """;
  static final String SURVEY =
      """
      {"@type":"odpt:PassengerSurvey","odpt:operator":"odpt.Operator:Odakyu",
       "dc:date":"2026-10-01T00:00:00Z","owl:sameAs":"odpt.PassengerSurvey:Odakyu.Test",
       "odpt:station":["odpt.Station:Odakyu.Odawara.Test"],"odpt:railway":["odpt.Railway:Odakyu.Odawara"],"odpt:includeAlighting":true,
       "odpt:passengerSurveyObject":[{"odpt:surveyYear":2021,"odpt:passengerJourneys":42},
       {"odpt:surveyYear":2019,"odpt:passengerJourneys":100}]}
      """;
  static final String TABLE =
      """
      {"@type":"odpt:StationTimetable","odpt:operator":"odpt.Operator:Odakyu",
       "dc:date":"2026-10-01T00:00:00Z","dct:issued":"2026-09-01",
       "owl:sameAs":"odpt.StationTimetable:Odakyu.Test.Weekday",
       "odpt:station":"odpt.Station:Odakyu.Odawara.Test","odpt:railway":"odpt.Railway:Odakyu.Odawara",
       "odpt:railDirection":"odpt.RailDirection:Inbound","odpt:calendar":"odpt.Calendar:Weekday",
       "odpt:stationTimetableObject":[{"odpt:departureTime":"00:05","odpt:trainType":"odpt.TrainType:Odakyu.Local",
       "odpt:destinationStation":["odpt.Station:Odakyu.Odawara.Test"]},
       {"odpt:departureTime":"04:30"},{"odpt:departureTime":"23:58"}]}
      """;
  @TempDir Path dir;
  @Autowired StationImport importer;
  @Autowired TestClock time;
  @Autowired JdbcTemplate jdbc;
  @LocalServerPort int port;

  @BeforeEach
  void start() throws IOException {
    time.set(Instant.parse(NOW));
    files("Odakyu", STATION, SURVEY, TABLE);
  }

  void files(String op, String station, String survey, String table) throws IOException {
    Path root = Files.createDirectories(dir.resolve(op));
    Files.writeString(root.resolve("Station.json"), "[" + station + "]");
    Files.writeString(root.resolve("PassengerSurvey.json"), "[" + survey + "]");
    Files.writeString(root.resolve("StationTimetable.json"), "[" + table + "]");
  }

  void load() throws IOException {
    importer.load(dir, "Odakyu", Map.of());
  }

  @AfterEach
  void clear() {
    jdbc.update("delete from odpt_station_info where operator_id in ('Odakyu','JR-East','Toei')");
    jdbc.update(
        "update odpt_station_imports set skipped=0, changed=0, stations=0, surveys=0, timetables=0, stations_fetched_at=null, surveys_fetched_at=null, timetables_fetched_at=null where operator_id in ('Odakyu','JR-East','Toei')");
  }

  ResponseEntity<JsonNode> get(String id) {
    return RestClient.create("http://localhost:" + port)
        .get()
        .uri("/api/stations/" + id + "/info")
        .retrieve()
        .toEntity(JsonNode.class);
  }

  @Test
  void midnightAndSeparatePassengerMeanings(@Autowired QueryContracts contracts) throws Exception {
    files(
        "JR-East",
        jr(STATION),
        jr(SURVEY).replace("true", "false").replace("2021", "2020"),
        jr(TABLE));
    importer.load(dir, "JR-East", Map.of());
    load();
    var response = contracts.capture("odpt-station-info", () -> get("s004387")).value();
    assertThat(response.getHeaders().getCacheControl()).contains("no-store");
    var body = response.getBody();
    assertThat(body.path("serviceDate").asString()).isEqualTo("2026-12-21");
    assertThat(body.path("passengers").size()).isEqualTo(2);
    assertThat(body.at("/passengers/0/operator").asString()).isEqualTo("JR-East");
    assertThat(body.at("/passengers/0/includeAlighting").asBoolean()).isFalse();
    assertThat(body.at("/passengers/0/stale").asBoolean()).isTrue();
    assertThat(body.at("/passengers/1/includeAlighting").asBoolean()).isTrue();
    assertThat(body.at("/passengers/1/stale").asBoolean()).isFalse();
    assertThat(body.at("/passengers/1/journeys").asInt()).isEqualTo(42);
    assertThat(body.at("/passengers/1/railways/0").asString())
        .isEqualTo("odpt.Railway:Odakyu.Odawara");
    assertThat(body.at("/exits/0/codes/0").asString()).isEqualTo("ug.Poi:North");
    var board = body.at("/timetables/1");
    assertThat(board.path("line").asString()).isEqualTo("655f3e84e3");
    assertThat(board.at("/first/time").asString()).isEqualTo("04:30");
    assertThat(board.at("/last/time").asString()).isEqualTo("00:05");
    assertThat(board.at("/next/0/dayOffset").asInt()).isEqualTo(1);
    assertThat(board.at("/next/0/destinations/0/code").asString()).isEqualTo(CODE);
    assertThat(board.at("/next/0/destinations/0/stationId").asString()).isEqualTo("s004387");
    assertThat(board.at("/next/0/trainType").asString()).endsWith("Local");
    assertThat(board.at("/source/issued").asString()).isEqualTo("2026-09-01");
    assertThat(board.at("/source/credit").asString()).contains("小田急");
    assertThat(get("s003700").getBody().path("timetables").size()).isZero();
  }

  static String jr(String row) {
    return row.replace("Odakyu", "JR-East").replace("Odawara", "Yokohama");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "2026-12-25T18:00:00Z",
        "2027-01-11T00:00:00Z",
        "2026-09-22T00:00:00Z",
        "2026-12-30T00:00:00Z"
      })
  void holidaysAndServiceBoundary(String now) throws IOException {
    files("Odakyu", STATION, SURVEY, TABLE.replace("Weekday", "SaturdayHoliday"));
    load();
    time.set(Instant.parse(now));
    var body = get("s004387").getBody();
    assertThat(body.path("calendar").asString()).isEqualTo("SaturdayHoliday");
    assertThat(body.path("timetables").size()).isOne();
    assertThat(body.path("specialScheduleUnverified").asBoolean())
        .isEqualTo(now.startsWith("2026-12-30"));
    assertThat(body.path("scheduledOnly").asBoolean()).isTrue();
  }

  @Test
  void changedOnlyAndRollbackAfterFlushing() throws IOException {
    load();
    files("Odakyu", STATION, SURVEY.replace("42", "77"), TABLE);
    load();
    assertThat(changed()).isZero();
    String updated = SURVEY.replace("42", "78").replace("10-01", "11-01");
    String rows =
        IntStream.range(0, 80)
            .mapToObj(i -> TABLE.replace("Test.Weekday", "Test" + i + ".Weekday"))
            .collect(Collectors.joining(","));
    files("Odakyu", STATION, updated, rows + "," + TABLE.replace("04:30", "27:00"));
    assertThatThrownBy(() -> importer.load(dir, "Odakyu", Map.of()))
        .isInstanceOf(RuntimeException.class);
    assertThat(get("s004387").getBody().at("/passengers/0/journeys").asInt()).isEqualTo(42);
    assertThat(get("s004387").getBody().path("timetables").size()).isOne();
    files("Odakyu", STATION, updated, TABLE.replace("09-01", "09-02"));
    load();
    assertThat(changed()).isEqualTo(2);
    assertThat(get("s004387").getBody().at("/passengers/0/journeys").asInt()).isEqualTo(78);
  }

  int changed() {
    return jdbc.queryForObject(
        "select changed from odpt_station_imports where operator_id='Odakyu'", Integer.class);
  }

  @Test
  void lessThanHalfRejectedAndHalfAccepted() throws IOException {
    String other = TABLE.replace("Test.Weekday", "Other.Weekday");
    files(
        "Odakyu",
        STATION,
        SURVEY,
        TABLE
            + ","
            + other
            + ","
            + other.replace("Other", "Third")
            + ","
            + other.replace("Other", "Fourth"));
    load();
    files("Odakyu", STATION, SURVEY, TABLE);
    assertThatThrownBy(this::load).isInstanceOf(IllegalArgumentException.class);
    assertThat(get("s004387").getBody().path("timetables").size()).isEqualTo(4);
    files("Odakyu", STATION, SURVEY, TABLE + "," + other);
    load();
    assertThat(get("s004387").getBody().path("timetables").size()).isEqualTo(2);
  }

  @Test
  void sameNameWrongLocationOrLineOrNameIsDropped() throws IOException {
    var wrong = STATION.replace("Test", "Other");
    files(
        "Odakyu",
        STATION
            + ","
            + wrong.replace("35.5427", "36.5427")
            + ","
            + wrong.replace("Other", "Second").replace("Odawara", "Tama")
            + ","
            + wrong.replace("Other", "Third").replace("町田", "新宿"),
        SURVEY,
        TABLE);
    importer.load(dir, "Odakyu", Map.of());
    assertThat(
            jdbc.queryForObject(
                "select skipped from odpt_station_imports where operator_id='Odakyu'",
                Integer.class))
        .isEqualTo(3);
  }

  @Test
  void concurrentManualRunsSerialize() throws Exception {
    var barrier = new CyclicBarrier(2);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var results =
          IntStream.range(0, 2)
              .mapToObj(
                  i ->
                      executor.submit(
                          () -> {
                            barrier.await();
                            load();
                            return true;
                          }))
              .toList();
      for (var result : results) assertThat(result.get()).isTrue();
    }
    assertThat(changed()).isZero();
    assertThat(get("s004387").getBody().path("passengers").size()).isOne();
  }

  @Test
  void expiresAtMidnightEvenDuringPreviousServiceDay() throws IOException {
    load();
    files("Toei", toei(STATION), toei(SURVEY), toei(TABLE));
    importer.load(dir, "Toei", Map.of());
    time.set(Instant.parse("2027-03-12T14:59:59Z"));
    assertThat(get("s004387").getBody().path("validUntil").asString())
        .isEqualTo("2027-03-12T15:00:00Z");
    time.set(Instant.parse("2027-03-12T15:00:00Z"));
    assertThatThrownBy(this::load).isInstanceOf(IllegalStateException.class);
    assertThat(get("s004387").getBody().path("passengers").size()).isZero();
    var standard = get("s003700").getBody();
    assertThat(standard.at("/passengers/0/source/credit").asString()).contains("東京都交通局");
    assertThat(standard.at("/passengers/0/source/terms").asString()).isEqualTo("CC_BY_4_0");
    assertThat(standard.path("validUntil").asString()).isEqualTo("2027-03-12T15:01:00Z");
    importer.purge();
    importer.load(dir, "Toei", Map.of());
    assertThat(get("s003700").getBody().path("timetables").size()).isOne();

    assertThat(
            jdbc.queryForObject(
                "select count(*) from odpt_station_info where operator_id='Odakyu'", Integer.class))
        .isZero();
  }

  static String toei(String row) {
    return row.replace("Odakyu", "Toei")
        .replace("Odawara", "Shinjuku")
        .replace("町田", "新宿")
        .replace("35.5427", "35.69005")
        .replace("139.4458", "139.69971");
  }

  @Test
  void commandSplitsBothCatalogsAndPurgesOnlyChallenge(@Autowired StationArchive archive)
      throws Exception {
    files(
        "challenge",
        STATION + "," + jr(STATION),
        SURVEY + "," + jr(SURVEY),
        TABLE + "," + jr(TABLE));
    files("standard", toei(STATION), toei(SURVEY), toei(TABLE));
    try (var command = new AnnotationConfigApplicationContext()) {
      command.getEnvironment().setActiveProfiles("station-import");
      TestPropertySourceUtils.addInlinedPropertiesToEnvironment(
          command, "road.station.directory=" + dir, "road.station.offline=true");
      command.getBeanFactory().registerSingleton("archive", archive);
      command.register(StationCommand.class);
      command.refresh();
      AvailabilityChangeEvent.publish(command, ReadinessState.ACCEPTING_TRAFFIC);
      assertThat(command.isActive()).isFalse();
    }
    assertThat(get("s004387").getBody().path("passengers").size()).isEqualTo(2);
    assertThat(get("s003700").getBody().path("passengers").size()).isOne();
    time.set(Instant.parse("2027-03-12T15:00:00Z"));
    archive.sync(dir, true);
    assertThat(dir.resolve("challenge")).doesNotExist();
    assertThat(dir.resolve("standard/Station.json")).exists();
  }

  void receipt(String kind, String fetched) throws IOException {
    Path root = dir.resolve("standard");
    Files.writeString(
        root.resolve(kind + ".etag"),
        "\"abc\"\n" + Files.size(root.resolve(kind + ".json")) + "\n" + fetched);
  }

  void provideStandardOnly() throws IOException {
    time.set(StationInfoController.END);
    files("standard", toei(STATION), toei(SURVEY), toei(TABLE));
  }

  @Test
  void eachSourceTellsWhenItsOwnFileWasFetched(@Autowired StationArchive archive)
      throws IOException {
    provideStandardOnly();
    receipt("Station", "2026-12-22T18:40:10Z");
    receipt("PassengerSurvey", "2026-12-22T18:40:11Z");
    receipt("StationTimetable", "2026-12-22T18:40:12Z");
    archive.sync(dir, true);
    var body = get("s003700").getBody();
    assertThat(body.at("/exits/0/source/fetchedAt").asString()).isEqualTo("2026-12-22T18:40:10Z");
    assertThat(body.at("/passengers/0/source/fetchedAt").asString())
        .isEqualTo("2026-12-22T18:40:11Z");
    assertThat(body.at("/timetables/0/source/fetchedAt").asString())
        .isEqualTo("2026-12-22T18:40:12Z");
    assertThat(body.at("/timetables/0/source/updated").asString())
        .isEqualTo("2026-10-01T00:00:00Z");

    receipt("StationTimetable", "2026-12-29T19:00:05Z");
    archive.sync(dir, true);
    assertThat(
            jdbc.queryForObject(
                "select changed from odpt_station_imports where operator_id='Toei'", Integer.class))
        .isZero();
    body = get("s003700").getBody();
    assertThat(body.at("/passengers/0/source/fetchedAt").asString())
        .isEqualTo("2026-12-22T18:40:11Z");
    assertThat(body.at("/timetables/0/source/fetchedAt").asString())
        .isEqualTo("2026-12-29T19:00:05Z");
  }

  @Test
  void unknownFetchTimeIsExplicitNull(@Autowired StationArchive archive) throws IOException {
    provideStandardOnly();
    receipt("StationTimetable", "2026-12-22T18:40:12Z");
    archive.sync(dir, true);
    var body = get("s003700").getBody();
    for (String source : List.of("/passengers/0/source", "/exits/0/source")) {
      assertThat(body.at(source).has("fetchedAt")).isTrue();
      assertThat(body.at(source + "/fetchedAt").isNull()).isTrue();
    }
    assertThat(body.at("/timetables/0/source/fetchedAt").isNull()).isFalse();

    Files.delete(dir.resolve("standard/StationTimetable.etag"));
    archive.sync(dir, true);
    body = get("s003700").getBody();
    assertThat(body.at("/timetables/0/source").has("fetchedAt")).isTrue();
    assertThat(body.at("/timetables/0/source/fetchedAt").isNull()).isTrue();
  }

  @Test
  void failedImportKeepsTheTimeOfTheServedData() throws IOException {
    var before = Instant.parse("2026-12-15T19:00:05Z");
    var after = Instant.parse("2026-12-22T19:00:05Z");
    importer.load(dir, "Odakyu", Map.of("PassengerSurvey", before));
    files("Odakyu", STATION, SURVEY, TABLE.replace("04:30", "27:00"));
    assertThatThrownBy(() -> importer.load(dir, "Odakyu", Map.of("PassengerSurvey", after)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(get("s004387").getBody().at("/passengers/0/source/fetchedAt").asString())
        .isEqualTo(before.toString());
  }

  @Test
  void refusesTruncatedBulk(@Autowired StationArchive archive) throws IOException {
    files("standard", toei(STATION), toei(SURVEY), toei(TABLE));
    String rows =
        IntStream.range(0, 1000)
            .mapToObj(i -> TABLE.replace("Test.Weekday", "Test" + i + ".Weekday"))
            .collect(Collectors.joining(","));
    files("challenge", STATION, SURVEY, rows);
    assertThatThrownBy(() -> archive.sync(dir, true)).isInstanceOf(IllegalArgumentException.class);
    assertThat(changed()).isZero();
  }

  @Test
  void danglingReferencesFromTheProviderAreAllowed() throws IOException {
    files(
        "Odakyu",
        STATION.replace(
            "\"odpt:exit\"",
            "\"odpt:passengerSurvey\":[\"odpt.PassengerSurvey:Odakyu.Absent\"],\"odpt:exit\""),
        SURVEY,
        TABLE);
    load();
    assertThat(get("s004387").getBody().path("timetables").size()).isOne();
  }

  @ParameterizedTest
  @CsvSource({
    "2026-12-26T02:00:00Z, 04:31",
    "2026-12-27T02:00:00Z, 04:32",
    "2026-12-25T02:00:00Z, 04:30",
    "2027-01-11T02:00:00Z, 04:32"
  })
  void separateSaturdayAndHolidayTables(String now, String first) throws IOException {
    String saturday = TABLE.replace("Weekday", "Saturday").replace("04:30", "04:31");
    String holiday = TABLE.replace("Weekday", "Holiday").replace("04:30", "04:32");
    files("Odakyu", STATION, SURVEY, TABLE + "," + saturday + "," + holiday);
    load();
    time.set(Instant.parse(now));
    var tables = get("s004387").getBody().path("timetables");
    assertThat(tables.size()).isOne();
    assertThat(tables.at("/0/first/time").asString()).isEqualTo(first);
  }

  @Test
  void wrongOperatorCannotReplace() throws IOException {
    load();
    files("Odakyu", STATION, SURVEY, jr(TABLE));
    assertThatThrownBy(this::load).isInstanceOf(IllegalArgumentException.class);
    assertThat(get("s004387").getBody().path("exits").size()).isOne();
  }

  @Test
  void serviceSwitchesAtThreeAndCapsUpcoming() throws IOException {
    files(
        "Odakyu",
        STATION,
        SURVEY,
        TABLE
            .replace("00:05", "24:05")
            .replace("23:58", "23:58\"},{\"odpt:departureTime\":\"06:40"));
    load();
    time.set(Instant.parse("2026-12-21T17:59:59Z"));
    var before = get("s004387").getBody();
    assertThat(before.path("serviceDate").asString()).isEqualTo("2026-12-21");
    assertThat(before.at("/timetables/0/last/time").asString()).isEqualTo("00:05");
    assertThat(before.at("/timetables/0/next").isEmpty()).isTrue();
    time.set(Instant.parse("2026-12-21T18:00:00Z"));
    var after = get("s004387").getBody();
    assertThat(after.path("serviceDate").asString()).isEqualTo("2026-12-22");
    assertThat(after.at("/timetables/0/next").size()).isEqualTo(3);
    assertThat(after.at("/timetables/0/next/0/time").asString()).isEqualTo("04:30");
  }

  @Test
  void largerThanLookupLimitAndTruncatedTail() throws IOException {
    var file = dir.resolve("Odakyu/StationTimetable.json");
    try (var writer = Files.newBufferedWriter(file)) {
      writer.write("[");
      for (int i = 0; i < 1001; i++) {
        if (i > 0) writer.write(",");
        writer.write(TABLE.replace("Test.Weekday", "Test" + i + ".Weekday"));
      }
      writer.write("]");
    }
    importer.load(dir, "Odakyu", Map.of());
    assertThat(changed()).isEqualTo(1003);
    Files.writeString(file, "[" + TABLE);
    assertThatThrownBy(this::load).isInstanceOf(RuntimeException.class);
    assertThat(changed()).isEqualTo(1003);
  }

  @Test
  void independentCompanyTransactions() throws IOException {
    files("JR-East", jr(STATION), jr(SURVEY), jr(TABLE));
    importer.load(dir, "JR-East", Map.of());
    Files.delete(dir.resolve("Odakyu/StationTimetable.json"));
    assertThatThrownBy(this::load).isInstanceOf(IOException.class);
    assertThat(get("s004387").getBody().path("passengers").size()).isOne();
  }

  @Test
  void readerSeesOldVersionWhileReplacementIsUncommitted(
      @Autowired org.springframework.transaction.support.TransactionTemplate tx) throws Exception {
    load();
    var locked = new java.util.concurrent.CountDownLatch(1);
    var finish = new java.util.concurrent.CountDownLatch(1);
    files("Odakyu", STATION, SURVEY.replace("42", "84").replace("10-01", "11-01"), TABLE);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var writer =
          executor.submit(
              () ->
                  tx.executeWithoutResult(
                      status -> {
                        try {
                          load();
                          locked.countDown();
                          assertThat(finish.await(10, java.util.concurrent.TimeUnit.SECONDS))
                              .isTrue();
                        } catch (Exception e) {
                          throw new AssertionError(e);
                        }
                      }));
      try {
        assertThat(locked.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        var read = executor.submit(() -> get("s004387").getBody());
        assertThat(
                read.get(5, java.util.concurrent.TimeUnit.SECONDS)
                    .at("/passengers/0/journeys")
                    .asInt())
            .isEqualTo(42);
      } finally {
        finish.countDown();
      }
      writer.get();
    }
    assertThat(get("s004387").getBody().at("/passengers/0/journeys").asInt()).isEqualTo(84);
  }

  @Test
  void standardSubstituteHolidayAfterChallenge() throws IOException {
    files("Toei", toei(STATION), toei(SURVEY), toei(TABLE).replace("Weekday", "SaturdayHoliday"));
    time.set(Instant.parse("2027-03-22T02:00:00Z"));
    importer.load(dir, "Toei", Map.of());
    var body = get("s003700").getBody();
    assertThat(body.path("calendar").asString()).isEqualTo("SaturdayHoliday");
    assertThat(body.path("timetables").size()).isOne();
  }

  @Test
  void droppedMappingsCannotSilentlyEraseMostDepartures() throws IOException {
    String other = TABLE.replace("Test.Weekday", "Other.Weekday");
    String third = TABLE.replace("Test.Weekday", "Third.Weekday");
    files("Odakyu", STATION, SURVEY, TABLE + "," + other + "," + third);
    load();
    files(
        "Odakyu",
        STATION,
        SURVEY,
        TABLE + "," + (other + "," + third).replace(CODE, CODE + "Absent"));
    assertThatThrownBy(this::load).isInstanceOf(IllegalArgumentException.class);
    assertThat(get("s004387").getBody().path("timetables").size()).isEqualTo(3);
  }
}
