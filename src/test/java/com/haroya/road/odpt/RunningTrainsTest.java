package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class RunningTrainsTest {
  private static final String TAMA = "bb8f2f1e4c";
  private static final List<String> NAMES =
      List.of("新百合ヶ丘", "五月台", "栗平", "黒川", "はるひ野", "小田急永山", "小田急多摩センター", "唐木田");
  private static final String INOKASHIRA = "2b20b4008e";
  private static final Instant NOON = Instant.parse("2026-12-23T03:00:00Z");
  private static Instant fetched = Instant.parse("2026-12-22T19:57:52Z");

  @TempDir Path dir;
  @Autowired StationImport importer;
  @Autowired TestClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired FeedPasses passes;
  @Autowired RunningTrains trains;
  @LocalServerPort int port;

  @AfterEach
  void clear() {
    jdbc.update("delete from odpt_station_info where operator_id in ('Odakyu','Keio')");
    jdbc.update(
        "update odpt_station_imports set skipped=0, changed=0, stations=0, surveys=0, timetables=0, stations_fetched_at=null, surveys_fetched_at=null, timetables_fetched_at=null where operator_id in ('Odakyu','Keio')");
  }

  private ResponseEntity<JsonNode> get(String path) {
    return get(path, passes.issue().pass());
  }

  private ResponseEntity<JsonNode> get(String path, String pass) {
    var request = RestClient.create("http://localhost:" + port).get().uri("/api/lines/" + path);
    if (pass != null) request.header(FeedGate.PASS, pass);
    return request.exchange(
        (sent, response) ->
            ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .body(response.bodyTo(JsonNode.class)));
  }

  @Test
  void aPassIsAlwaysNeeded() {
    assertThat(get(TAMA + "/running", null).getStatusCode().value()).isEqualTo(401);
    assertThat(get(TAMA + "/running", "x").getBody().path("error").asString())
        .isEqualTo("feed_pass");
  }

  private JsonNode running() {
    return get(TAMA + "/running").getBody();
  }

  private static String station(int i) throws IOException {
    return station("Odakyu", "Tama", TAMA, NAMES.get(i), i);
  }

  private static String station(String operator, String railway, String line, String name, int i)
      throws IOException {
    var row =
        new ClassPathResource("flag-stations.tsv")
            .getContentAsString(StandardCharsets.UTF_8)
            .lines()
            .map(s -> s.split("\t", -1))
            .filter(f -> f.length == 5 && f[4].contains(line) && f[1].contains(name))
            .findFirst()
            .orElseThrow();
    double lon = Math.toDegrees(Double.parseDouble(row[2]) / 6378137);
    double lat =
        Math.toDegrees(2 * Math.atan(Math.exp(Double.parseDouble(row[3]) / 6378137)) - Math.PI / 2);
    String code = operator + "." + railway;
    return """
        {"@type":"odpt:Station","odpt:operator":"odpt.Operator:%s","dc:date":"2026-10-01T00:00:00Z",
         "owl:sameAs":"odpt.Station:%s.S%d","dc:title":"%s",
         "odpt:railway":"odpt.Railway:%s","geo:lat":%s,"geo:long":%s}
        """
        .formatted(operator, code, i, name, code, lat, lon);
  }

  private static String table(int i, boolean out, String day, List<Integer> starts) {
    int ride = 2 * (out ? i : 7 - i);
    String departures =
        starts.stream()
            .map(start -> start + ride)
            .map(
                minute ->
                    """
                    {"odpt:departureTime":"%02d:%02d","odpt:trainType":"odpt.TrainType:Odakyu.Local",
                     "odpt:trainNumber":"SECRET%d","odpt:destinationStation":["odpt.Station:Odakyu.Tama.S%d"]}
                    """
                        .formatted(minute / 60 % 24, minute % 60, minute - ride, out ? 7 : 0))
            .collect(Collectors.joining(","));
    String way = out ? "Outbound" : "Inbound";
    return """
        {"@type":"odpt:StationTimetable","odpt:operator":"odpt.Operator:Odakyu","dc:date":"%s",
         "owl:sameAs":"odpt.StationTimetable:Odakyu.Tama.S%d.%s.%s","odpt:station":"odpt.Station:Odakyu.Tama.S%d",
         "odpt:railway":"odpt.Railway:Odakyu.Tama","odpt:railDirection":"odpt.RailDirection:%s",
         "odpt:calendar":"odpt.Calendar:%s","odpt:stationTimetableObject":[%s]}
        """
        .formatted(fetched, i, way, day, i, way, day, departures);
  }

  private void load(List<Integer> weekday, List<Integer> holiday) throws IOException {
    fetched = fetched.plusSeconds(1);
    var stations = new ArrayList<String>();
    var tables = new ArrayList<String>();
    for (int i = 0; i < 8; i++) {
      stations.add(station(i));
      for (boolean out : List.of(true, false)) {
        if (i == (out ? 7 : 0)) continue;
        tables.add(table(i, out, "Weekday", weekday));
        tables.add(table(i, out, "SaturdayHoliday", holiday));
      }
    }
    Path root = Files.createDirectories(dir.resolve("Odakyu"));
    Files.writeString(root.resolve("Station.json"), stations.toString());
    Files.writeString(root.resolve("PassengerSurvey.json"), "[]");
    Files.writeString(root.resolve("StationTimetable.json"), tables.toString());
    importer.load(dir, "Odakyu", Map.of("StationTimetable", fetched));
  }

  private static List<Integer> every(int minutes) {
    return IntStream.iterate(300, m -> m < 1500, m -> m + minutes).boxed().toList();
  }

  private static List<Integer> minutes(JsonNode train, String field) {
    return train.path("legs").values().stream().map(l -> l.path(field).asInt() / 60).toList();
  }

  @Test
  void onlyTrainsOnTheTrackNowAndTheSecondReadIsSmall(@Autowired QueryContracts contracts)
      throws Exception {
    load(every(30), every(60));
    clock.set(NOON.plusSeconds(301));
    var response = contracts.capture("odpt-running-first", () -> get(TAMA + "/running")).value();
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    var body = response.getBody();
    assertThat(body.path("line").asString()).isEqualTo(TAMA);
    assertThat(body.path("serviceDay").asString()).isEqualTo("2026-12-23");
    assertThat(body.path("estimated").asBoolean()).isTrue();
    assertThat(body.at("/source/credit").asString()).startsWith("小田急電鉄 / ");
    assertThat(body.at("/source/fetchedAt").asString()).isEqualTo(fetched.toString());
    assertThat(body.path("asOf").asString()).isEqualTo("2026-12-23T03:05:01Z");
    assertThat(body.path("validUntil").asString()).isEqualTo("2026-12-23T03:10:01Z");
    assertThat(body.path("trains").size()).isEqualTo(2);
    for (var train : body.path("trains")) {
      assertThat(train.path("id").asLong()).isGreaterThanOrEqualTo(1_000_000_000L);
      assertThat(train.path("trainType").asString()).isEqualTo("odpt.TrainType:Odakyu.Local");
      assertThat(minutes(train, "depart")).containsExactly(724, 726, 728, 730, 732);
      assertThat(train.path("legs").values())
          .allSatisfy(
              leg ->
                  assertThat(leg.propertyNames())
                      .containsExactly("from", "to", "depart", "arrive", "leave"));
    }
    assertThat(body.toString()).doesNotContain("SECRET");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from odpt_station_info where operator_id='Odakyu' and payload like '%SECRET%'",
                Integer.class))
        .isEqualTo(28);
    clock.set(NOON.plusSeconds(302));
    var again = contracts.capture("odpt-running-again", () -> get(TAMA + "/running")).value();
    assertThat(again.getBody().path("trains")).isEqualTo(body.path("trains"));
    assertThat(get(TAMA + "/running?at=2026-12-23T09:00:00Z&time=1080").getBody().path("trains"))
        .isEqualTo(body.path("trains"));
  }

  @Test
  void theNextTrainsToBoardWithWhenTheyGetThere(@Autowired QueryContracts contracts)
      throws Exception {
    assertThat(get(TAMA + "/boarding?from=a&to=b", null).getStatusCode().value()).isEqualTo(401);
    load(every(30), every(60));
    clock.set(NOON.plusSeconds(301));
    var path = TrainRoute.path(TAMA);
    boolean out = names(path.getFirst()).contains(NAMES.getFirst());
    String from = path.get(out ? 1 : 6);
    String to = path.get(out ? 5 : 2);
    var response =
        contracts
            .capture("odpt-boarding", () -> get(TAMA + "/boarding?from=" + from + "&to=" + to))
            .value();
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    var body = response.getBody();
    assertThat(body.path("estimated").asBoolean()).isTrue();
    assertThat(body.at("/source/credit").asString()).startsWith("小田急電鉄 / ");
    assertThat(body.path("trains").values().stream().map(t -> t.path("depart").asInt() / 60))
        .containsExactly(752, 782, 812);
    var train = body.at("/trains/0");
    assertThat(train.propertyNames())
        .containsExactly("depart", "arrive", "trainType", "destination", "waits");
    assertThat(train.path("arrive").asInt()).isEqualTo(760 * 60 - 30);
    assertThat(train.path("waits").size()).isZero();
    assertThat(body.toString()).doesNotContain("SECRET");
    assertThat(get(TAMA + "/boarding?from=nowhere&to=" + to).getBody().path("trains").size())
        .isZero();
    assertThat(get(TAMA + "/boarding?from=" + from).getStatusCode().value()).isEqualTo(400);
  }

  private static String names(String id) throws IOException {
    return new ClassPathResource("flag-stations.tsv")
        .getContentAsString(StandardCharsets.UTF_8)
        .lines()
        .map(row -> row.split("\t", -1))
        .filter(row -> row[0].equals(id))
        .findFirst()
        .orElseThrow()[1];
  }

  @Test
  void oneTrainIsToldFromEndToEndWhileItRuns() throws IOException {
    load(List.of(700), List.of());
    clock.set(Instant.parse("2026-12-22T02:49:00Z"));
    var train = running().path("trains").path(0);
    long id = train.path("id").asLong();
    assertThat(train.path("legs").size()).isLessThan(7);
    var course = get(TAMA + "/running/" + id).getBody();
    assertThat(course.path("id").asLong()).isEqualTo(id);
    assertThat(course.path("source").path("credit").asString()).isNotBlank();
    assertThat(course.path("sections").size()).isEqualTo(1);
    var section = course.path("sections").path(0);
    assertThat(section.path("line").asString()).isEqualTo(TAMA);
    assertThat(minutes(section, "depart")).startsWith(700, 702).hasSize(7);
    assertThat(course.toString()).doesNotContain("SECRET");
    assertThat(get(TAMA + "/running/" + id, null).getStatusCode().value()).isEqualTo(401);
    assertThat(get(TAMA + "/running/1").getStatusCode().value()).isEqualTo(404);
    assertThat(get("nowhere/running/" + id).getStatusCode().value()).isEqualTo(404);
    clock.set(Instant.parse("2026-12-22T04:00:00Z"));
    assertThat(get(TAMA + "/running/" + id).getStatusCode().value()).isEqualTo(404);
  }

  @Test
  void aTrainIsStillGivenWholeForHalfAnHourAfterItShouldHaveArrived() throws IOException {
    load(List.of(700), List.of());
    clock.set(Instant.parse("2026-12-22T02:49:00Z"));
    var train = get(TAMA + "/runs").getBody().path("trains").path(0);
    long id = train.path("id").asLong();
    assertThat(minutes(train, "depart")).startsWith(700, 702).hasSize(7);
    assertThat(trains.find(TAMA, id).orElseThrow().parts().getFirst().legs()).hasSize(7);
    assertThat(trains.find(TAMA, id).orElseThrow().until()).isEqualTo(FeedPolicy.STATION_END);
    clock.set(Instant.parse("2026-12-22T03:23:00Z"));
    assertThat(running().path("trains").size()).isZero();
    assertThat(get(TAMA + "/runs").getBody().path("trains").size()).isEqualTo(2);
    assertThat(trains.find(TAMA, id)).isPresent();
    assertThat(trains.find("nowhere", id)).isEmpty();
    assertThat(trains.find(TAMA, 1)).isEmpty();
    clock.set(Instant.parse("2026-12-22T03:24:00Z"));
    assertThat(trains.find(TAMA, id)).isEmpty();
    assertThat(get(TAMA + "/runs", null).getStatusCode().value()).isEqualTo(401);
    assertThat(get("nowhere/runs").getStatusCode().value()).isEqualTo(404);
  }

  @Test
  void waitsFiveMinutesBeforeTheFirstStationAndLooksTwentyMinutesAhead() throws IOException {
    load(List.of(720), List.of(720));
    clock.set(NOON.minusSeconds(301));
    assertThat(running().path("trains").size()).isZero();
    clock.set(NOON.minusSeconds(300));
    assertThat(running().path("trains").size()).isEqualTo(2);
    assertThat(minutes(running().at("/trains/0"), "depart"))
        .containsExactly(720, 722, 724, 726, 728, 730, 732);
    load(List.of(720, 728), List.of(720));
    clock.set(NOON.plusSeconds(240));
    var trains = running().path("trains");
    assertThat(trains.size()).isEqualTo(4);
    assertThat(trains.values())
        .allSatisfy(
            t ->
                assertThat(minutes(t, "depart"))
                    .allMatch(minute -> minute <= 744)
                    .hasSizeLessThanOrEqualTo(7));
    clock.set(NOON.plusSeconds(14 * 60));
    assertThat(running().path("trains").size()).isEqualTo(2);
  }

  @Test
  void neverHandsOutTheWholeDay() throws IOException {
    load(every(10), every(10));
    for (int hour = 0; hour < 24; hour++) {
      clock.set(NOON.plusSeconds(hour * 3600L));
      var body = running();
      int second = ServiceDay.at(clock.instant()).second(clock.instant());
      assertThat(body.path("trains").size()).isLessThanOrEqualTo(6);
      assertThat(body.path("trains").values())
          .allSatisfy(
              t -> {
                assertThat(t.at("/legs/0/leave").asInt()).isGreaterThan(second);
                assertThat(minutes(t, "depart")).allMatch(m -> m * 60 <= second + 1200);
              });
    }
  }

  @Test
  void idStaysWhenTheFileIsReadAgain() throws IOException {
    load(every(30), every(60));
    clock.set(NOON.plusSeconds(301));
    var before = running();
    load(every(10), every(60));
    var after = running();
    assertThat(after.at("/source/fetchedAt").asString()).isEqualTo(fetched.toString());
    assertThat(after.path("trains").size()).isGreaterThan(before.path("trains").size());
    assertThat(after.path("trains").values()).containsAll(before.path("trains").values());
  }

  @ParameterizedTest
  @CsvSource({
    "2026-12-23T15:05:00Z, 2026-12-23, 2",
    "2026-12-23T17:59:59Z, 2026-12-23, 0",
    "2026-12-23T18:00:00Z, 2026-12-24, 0",
    "2026-12-29T15:05:00Z, 2026-12-29, 2",
    "2026-12-30T15:05:00Z, 2026-12-30, 0",
    "2026-12-30T03:05:00Z, 2026-12-30, 2",
    "2027-01-03T03:05:00Z, 2027-01-03, 2",
    "2027-01-04T03:05:00Z, 2027-01-04, 0"
  })
  void serviceDayRunsPastMidnightAndYearEndIsAHoliday(Instant now, String day, int trains)
      throws IOException {
    load(List.of(1438), List.of(720));
    clock.set(now);
    var body = running();
    assertThat(body.path("serviceDay").asString()).isEqualTo(day);
    assertThat(body.path("trains").size()).isEqualTo(trains);
    assertThat(body.path("source").isNull()).isFalse();
  }

  @Test
  void unknownLineIsNotFoundAndLinesWithRealPositionsAreEmpty(@Autowired QueryContracts contracts)
      throws Exception {
    var missing = contracts.capture("odpt-running-missing", () -> get("missing/running")).value();
    assertThat(missing.getStatusCode().value()).isEqualTo(404);
    assertThat(missing.getBody().path("error").asString()).isEqualTo("not_found");
    var toei = contracts.capture("odpt-running-live", () -> get("8bc738b932/running")).value();
    assertEmpty(toei);
  }

  private static String inokashira(int i, String departures) {
    return """
        {"@type":"odpt:StationTimetable","odpt:operator":"odpt.Operator:Keio","dc:date":"%s",
         "owl:sameAs":"odpt.StationTimetable:Keio.Inokashira.S%d.Outbound.Weekday",
         "odpt:station":"odpt.Station:Keio.Inokashira.S%d","odpt:railway":"odpt.Railway:Keio.Inokashira",
         "odpt:railDirection":"odpt.RailDirection:Outbound","odpt:calendar":"odpt.Calendar:Weekday",
         "odpt:stationTimetableObject":[%s]}
        """
        .formatted(fetched, i, i, departures);
  }

  private static String leaves(String time, String type, String number) {
    return """
        {"odpt:departureTime":"%s","odpt:trainType":"odpt.TrainType:Keio.%s",
         "odpt:trainNumber":"SECRET%s","odpt:destinationStation":["odpt.Station:Keio.Inokashira.S3"]}
        """
        .formatted(time, type, number);
  }

  @Test
  void aLineWithRealPositionsStillTellsWhereATrainWaitsForAnotherToPass() throws IOException {
    fetched = fetched.plusSeconds(1);
    var names = List.of("東松原", "明大前", "永福町", "西永福");
    var stations = new ArrayList<String>();
    for (int i = 0; i < names.size(); i++)
      stations.add(station("Keio", "Inokashira", INOKASHIRA, names.get(i), i));
    var tables =
        List.of(
            inokashira(0, leaves("12:00", "Local", "L")),
            inokashira(1, leaves("12:02", "Local", "L") + "," + leaves("12:04", "Express", "E")),
            inokashira(2, leaves("12:08", "Local", "L") + "," + leaves("12:06", "Express", "E")));
    Path root = Files.createDirectories(dir.resolve("Keio"));
    Files.writeString(root.resolve("Station.json"), stations.toString());
    Files.writeString(root.resolve("PassengerSurvey.json"), "[]");
    Files.writeString(root.resolve("StationTimetable.json"), tables.toString());
    importer.load(dir, "Keio", Map.of("StationTimetable", fetched));
    clock.set(NOON.plusSeconds(60));
    assertEmpty(get(INOKASHIRA + "/running"));
    var body = get(INOKASHIRA + "/runs").getBody();
    assertThat(body.at("/source/credit").asString()).startsWith("京王電鉄");
    assertThat(body.at("/source/fetchedAt").asString()).isEqualTo(fetched.toString());
    assertThat(body.toString()).doesNotContain("SECRET");
    var found = body.path("trains").values().stream().toList();
    assertThat(found).hasSize(2);
    var local =
        found.stream()
            .filter(train -> train.path("trainType").asString().endsWith("Local"))
            .findFirst()
            .orElseThrow();
    var express = found.stream().filter(train -> train != local).findFirst().orElseThrow();
    assertThat(minutes(local, "depart")).containsExactly(720, 722);
    var stop = local.path("legs").path(1);
    assertThat(stop.path("leave").asInt() - stop.path("arrive").asInt()).isEqualTo(270);
    var pass = express.path("legs").path(0);
    assertThat(pass.path("from").asString()).isEqualTo(stop.path("from").asString());
    assertThat(pass.path("to").asString()).isEqualTo(stop.path("to").asString());
    assertThat(pass.path("depart").asInt()).isGreaterThan(stop.path("depart").asInt());
    assertThat(pass.path("leave").asInt()).isLessThan(stop.path("leave").asInt());
    assertThat(trains.find(INOKASHIRA, local.path("id").asLong())).isEmpty();
  }

  @Test
  void noDataOrFinishedPeriodIsAnEmptyList() throws IOException {
    clock.set(NOON.plusSeconds(301));
    assertEmpty(get(TAMA + "/running"));
    load(every(30), every(30));
    assertThat(running().path("trains").size()).isEqualTo(2);
    var end = FeedPolicy.STATION_END;
    clock.set(end.minusSeconds(60));
    assertThat(running().path("source").isNull()).isFalse();
    assertThat(running().path("validUntil").asString()).isEqualTo(end.toString());
    clock.set(end);
    assertEmpty(get(TAMA + "/running"));
  }

  private static void assertEmpty(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    var body = response.getBody();
    assertThat(body.path("trains").isArray()).isTrue();
    assertThat(body.path("trains").size()).isZero();
    assertThat(body.has("source")).isTrue();
    assertThat(body.path("source").isNull()).isTrue();
  }

  @ParameterizedTest
  @CsvSource({
    "Odakyu, Tama, 小田急永山, s004086",
    "TokyoMetro, Fukutoshin, 明治神宮前〈原宿〉, 明治神宮前",
    "TokyoMetro, Marunouchi, 霞ケ関, 霞ヶ関",
    "TokyoMetro, Yurakucho, 麴町, 麹町",
    "Sotetsu, SotetsuShinYokohama, 西谷, 西谷",
    "Tobu, TobuSkytree, 獨協大学前<草加松原>, 獨協大学前",
    "Tobu, Utsunomiya, 江曽島, 江曾島",
    "Tobu, TobuUrbanPark, 南桜井, 南桜井",
    "Tobu, KoizumiBranch, 竜舞, 竜舞",
    "YokohamaMunicipal, Blue, 関内, 関内"
  })
  void officialSpellingsFindTheStation(String operator, String railway, String title, String name)
      throws IOException {
    var mapper = JsonMapper.builder().build();
    var op = Operator.select(mapper, operator, "").getFirst();
    var row =
        new ClassPathResource("flag-stations.tsv")
            .getContentAsString(StandardCharsets.UTF_8)
            .lines()
            .map(s -> s.split("\t", -1))
            .filter(f -> f.length == 5 && (f[0].equals(name) || f[1].equals(name)))
            .filter(f -> op.lines().stream().anyMatch(f[4]::contains))
            .findFirst()
            .orElseThrow();
    var station =
        mapper
            .createObjectNode()
            .put("dc:title", title)
            .put("odpt:railway", "odpt.Railway:" + operator + "." + railway)
            .put("geo:long", Math.toDegrees(Double.parseDouble(row[2]) / 6378137))
            .put(
                "geo:lat",
                Math.toDegrees(
                    2 * Math.atan(Math.exp(Double.parseDouble(row[3]) / 6378137)) - Math.PI / 2));
    assertThat(new StationMatch(op).find(station).id()).isEqualTo(row[0]);
  }
}
