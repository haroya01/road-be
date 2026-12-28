package com.haroya.road.odpt;

import static com.haroya.road.odpt.StationInfoTest.STATION;
import static com.haroya.road.odpt.StationInfoTest.SURVEY;
import static com.haroya.road.odpt.StationInfoTest.TABLE;
import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class StationTimetableTest {
  private static final String LINE = "655f3e84e3";
  @TempDir Path dir;
  @Autowired StationImport importer;
  @Autowired TestClock time;
  @Autowired JdbcTemplate jdbc;
  @Autowired FeedPasses passes;
  @Autowired FeedPolicy policy;
  @Autowired QueryContracts contracts;
  @LocalServerPort int port;

  @BeforeEach
  void start() throws IOException {
    time.set(Instant.parse("2026-12-22T21:50:00Z"));
    Path root = Files.createDirectories(dir.resolve("Odakyu"));
    Files.writeString(root.resolve("Station.json"), "[" + STATION + "]");
    Files.writeString(root.resolve("PassengerSurvey.json"), "[" + SURVEY + "]");
    String holiday =
        TABLE
            .replace("Calendar:Weekday", "Calendar:SaturdayHoliday")
            .replace("Test.Weekday", "Test.SaturdayHoliday")
            .replace("04:30", "05:10");
    Files.writeString(root.resolve("StationTimetable.json"), "[" + TABLE + "," + holiday + "]");
    importer.load(dir, "Odakyu", Map.of());
  }

  @AfterEach
  void clear() {
    jdbc.update("delete from odpt_station_info where operator_id='Odakyu'");
    jdbc.update(
        "update odpt_station_imports set skipped=0, changed=0, stations=0, surveys=0, timetables=0, stations_fetched_at=null, surveys_fetched_at=null, timetables_fetched_at=null where operator_id='Odakyu'");
  }

  private ResponseEntity<JsonNode> get(String path, String pass) {
    return get("s004387", path, pass);
  }

  private ResponseEntity<JsonNode> get(String station, String path, String pass) {
    var request =
        RestClient.create("http://localhost:" + port)
            .get()
            .uri("/api/stations/" + station + "/" + path);
    if (pass != null) request.header(FeedGate.PASS, pass);
    return request.exchange(
        (sent, response) ->
            ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .body(response.bodyTo(JsonNode.class)));
  }

  private ResponseEntity<JsonNode> day(String query) {
    return get("timetable/" + LINE + query, passes.issue().pass());
  }

  @Test
  void odoriChangesAtThreeAndThePreviousServiceDayStillUsesWeekdays() {
    jdbc.update(
        "insert into odpt_station_imports(operator_id,challenge,timetables,timetables_fetched_at) values('SapporoMunicipal',false,2,'2026-12-28 08:19:29')");
    try {
      var board =
          """
          {"operator":"SapporoMunicipal","line":"14e57b4c05","railway":"SapporoMunicipal.Namboku",
           "direction":"SapporoMunicipal.N16","source":{"credit":"札幌市交通局","terms":"test"},
           "departures":[{"time":"%s","dayOffset":0,"destinations":[]}]}
          """;
      String insert =
          "insert into odpt_station_info(code,operator_id,station_id,service_day,revision,payload) values(?,'SapporoMunicipal','s000233',?,'test',?)";
      jdbc.update(insert, "N07.N16.Weekday", "Weekday", board.formatted("06:50"));
      jdbc.update(insert, "N07.N16.SaturdayHoliday", "SaturdayHoliday", board.formatted("06:51"));
      time.set(Instant.parse("2026-12-28T17:59:59Z"));
      var before = get("s000233", "info", null).getBody();
      assertThat(before.path("serviceDate").asString()).isEqualTo("2026-12-28");
      assertThat(before.at("/timetables/0/first/time").asString()).isEqualTo("06:50");
      var preview =
          get("s000233", "timetable/14e57b4c05?date=2026-12-29", passes.issue().pass()).getBody();
      assertThat(preview.path("timetables").size()).isOne();
      assertThat(preview.at("/timetables/0/departures/0/time").asString()).isEqualTo("06:51");
      time.set(Instant.parse("2026-12-28T18:00:00Z"));
      var after = get("s000233", "info", null).getBody();
      assertThat(after.path("calendar").asString()).isEqualTo("SaturdayHoliday");
      assertThat(after.path("timetables").size()).isOne();
      assertThat(after.at("/timetables/0/first/time").asString()).isEqualTo("06:51");
      assertThat(day("").getBody().path("calendar").asString()).isEqualTo("Weekday");
    } finally {
      jdbc.update("delete from odpt_station_info where operator_id='SapporoMunicipal'");
      jdbc.update("delete from odpt_station_imports where operator_id='SapporoMunicipal'");
    }
  }

  @Test
  void aPassIsAlwaysNeeded() {
    assertThat(get("timetable/" + LINE, null).getStatusCode().value()).isEqualTo(401);
    assertThat(get("timetable/" + LINE, "x").getBody().path("error").asString())
        .isEqualTo("feed_pass");
    assertThat(get("info", null).getStatusCode().value()).isEqualTo(200);
  }

  @Test
  void theWholeServiceDayInOrder() throws Exception {
    var response = contracts.capture("odpt-station-day", () -> day("")).value();
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    var body = response.getBody();
    assertThat(body.path("serviceDate").asString()).isEqualTo("2026-12-23");
    assertThat(body.path("calendar").asString()).isEqualTo("Weekday");
    assertThat(body.path("line").asString()).isEqualTo(LINE);
    assertThat(body.path("timetables").size()).isOne();
    var board = body.path("timetables").get(0);
    assertThat(board.path("direction").asString()).isEqualTo("odpt.RailDirection:Inbound");
    assertThat(board.at("/source/credit").asString()).contains("小田急電鉄");
    assertThat(board.path("departures").valueStream().map(d -> d.path("time").asString()))
        .containsExactly("04:30", "23:58", "00:05");
    assertThat(board.at("/departures/2/dayOffset").asInt()).isOne();
    assertThat(board.at("/departures/2/trainType").asString())
        .isEqualTo("odpt.TrainType:Odakyu.Local");
  }

  @ParameterizedTest
  @CsvSource({
    "2026-12-22,Weekday,04:30,false",
    "2026-12-26,SaturdayHoliday,05:10,false",
    "2026-12-30,SaturdayHoliday,05:10,true"
  })
  void anotherDay(String date, String calendar, String first, boolean unverified) {
    var body = day("?date=" + date).getBody();
    assertThat(body.path("serviceDate").asString()).isEqualTo(date);
    assertThat(body.path("calendar").asString()).isEqualTo(calendar);
    assertThat(body.at("/timetables/0/departures/0/time").asString()).isEqualTo(first);
    assertThat(body.path("specialScheduleUnverified").asBoolean()).isEqualTo(unverified);
  }

  @ParameterizedTest
  @CsvSource({"2026-12-21", "2026-12-31", "tomorrow"})
  void daysOutOfReachAreRefused(String date) {
    assertThat(day("?date=" + date).getStatusCode().value()).isEqualTo(400);
  }

  @Test
  void otherLinesAndTheEndOfTheTermsGiveNothing() {
    String pass = passes.issue().pass();
    assertThat(get("timetable/other", pass).getBody().path("timetables").size()).isZero();
    time.set(policy.challengeEnd().minusSeconds(3600));
    pass = passes.issue().pass();
    assertThat(get("timetable/" + LINE, pass).getBody().path("timetables").size()).isOne();
    assertThat(
            get("timetable/" + LINE + "?date=2027-03-13", pass).getBody().path("timetables").size())
        .isZero();
    time.set(policy.challengeEnd());
    pass = passes.issue().pass();
    assertThat(get("timetable/" + LINE, pass).getBody().path("timetables").size()).isZero();
  }
}
