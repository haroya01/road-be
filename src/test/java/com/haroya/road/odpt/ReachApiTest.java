package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.odpt.StationData.Departure;
import com.haroya.road.odpt.StationData.Destination;
import com.haroya.road.odpt.StationData.Source;
import com.haroya.road.odpt.StationData.Timetable;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.IntStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@IntegrationTest
class ReachApiTest {
  private static final String TAMA = "bb8f2f1e4c";
  private static final String BORDER = "s004227";
  private static final List<String> STOPS =
      TrainRoute.path(TAMA).getFirst().equals(BORDER)
          ? TrainRoute.path(TAMA)
          : TrainRoute.path(TAMA).reversed();
  private static final String END = STOPS.getLast();
  private static final Instant NOON = Instant.parse("2026-12-23T03:00:00Z");
  private static Instant fetched = Instant.parse("2026-12-22T19:57:52Z");
  @TempDir static Path directory;

  @Autowired TestClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;
  @Autowired FeedPasses passes;
  @LocalServerPort int port;

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("road.timetable.directory", () -> directory.toString());
  }

  @AfterEach
  void clear() throws IOException {
    jdbc.update("delete from odpt_station_info where operator_id in ('Odakyu','JR-East')");
    jdbc.update("update odpt_station_imports set timetables_fetched_at=null");
    Files.deleteIfExists(directory.resolve("current.json"));
  }

  private ResponseEntity<JsonNode> get(String query, String pass) {
    var request = RestClient.create("http://localhost:" + port).get().uri("/api/reach?" + query);
    if (pass != null) request.header(FeedGate.PASS, pass);
    return request.exchange(
        (sent, response) ->
            ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .body(response.bodyTo(JsonNode.class)));
  }

  private ResponseEntity<JsonNode> get(String query) {
    return get(query, passes.issue().pass());
  }

  private static String between(String origin, String home) {
    return "origin=" + origin + "&home=" + home;
  }

  private void load(String operator, String railway, String line, List<String> stops) {
    fetched = fetched.plusSeconds(1);
    var source = new Source(operator + " credit", null, fetched, null);
    for (boolean out : List.of(true, false))
      for (int i = 0; i < stops.size(); i++) {
        if (i == (out ? stops.size() - 1 : 0)) continue;
        int ride = 3 * (out ? i : stops.size() - 1 - i);
        String end = out ? stops.getLast() : stops.getFirst();
        var destination = new Destination("odpt.Station:" + operator + ".Test." + end, end);
        var departures =
            IntStream.iterate(360, m -> m < 1380, m -> m + 20)
                .map(m -> m + ride)
                .mapToObj(
                    m ->
                        new Departure(
                            "%02d:%02d".formatted(m / 60 % 24, m % 60),
                            m / 1440,
                            "odpt.TrainType:" + operator + ".Local",
                            List.of(destination)))
                .toList();
        jdbc.update(
            "insert into odpt_station_info (code,operator_id,station_id,service_day,revision,payload) values (?,?,?,'Weekday','test',?)",
            "odpt.StationTimetable:" + operator + "." + railway + ".S" + i + "." + out,
            operator,
            stops.get(i),
            mapper.writeValueAsString(
                new Timetable(
                    operator,
                    source,
                    line,
                    "odpt.Railway:" + operator + "." + railway,
                    out ? "out" : "in",
                    departures,
                    null,
                    List.of())));
      }
    jdbc.update(
        "update odpt_station_imports set timetables_fetched_at=? where operator_id=?",
        LocalDateTime.ofInstant(fetched, ZoneOffset.UTC),
        operator);
  }

  private void publish(String version, String... rows) throws IOException {
    try (var out =
        new GZIPOutputStream(Files.newOutputStream(directory.resolve(version + ".reach.gz")))) {
      out.write((String.join("\n", rows) + "\n").getBytes(StandardCharsets.UTF_8));
    }
    Files.writeString(
        directory.resolve("current.json"), "{\"schema\":1,\"version\":\"" + version + "\"}");
  }

  @Test
  void answersWithoutHandingOutTheTimetable(@Autowired QueryContracts contracts) throws Exception {
    load("Odakyu", "Tama", TAMA, STOPS);
    clock.set(NOON);
    var response =
        contracts.capture("odpt-reach-first", () -> get(between(BORDER, BORDER))).value();
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    var body = response.getBody();
    assertThat(body.propertyNames())
        .containsExactly(
            "serviceDay", "time", "next", "estimated", "lines", "sources", "stations", "tracks");
    assertThat(body.path("serviceDay").asString()).isEqualTo("2026-12-23");
    assertThat(body.path("time").asInt()).isEqualTo(43200);
    assertThat(body.path("next").asInt()).isEqualTo(43200 + 1200);
    assertThat(body.path("estimated").asBoolean()).isTrue();
    assertThat(body.path("lines").values()).extracting(JsonNode::asString).containsExactly(TAMA);
    assertThat(body.at("/sources/0/credit").asString()).isEqualTo("Odakyu credit");
    assertThat(body.at("/sources/0/fetchedAt").asString()).isEqualTo(fetched.toString());
    assertThat(body.at("/sources/0").has("lines")).isFalse();
    assertThat(body.path("stations").propertyNames()).containsExactlyInAnyOrderElementsOf(STOPS);
    assertThat(body.path("tracks").size()).isEqualTo(STOPS.size() - 1);
    var end = body.path("stations").path(END);
    assertThat(end.path("light").asString()).isEqualTo("day");
    assertThat(end.path("arrival").asInt()).isEqualTo(44400 + 21 * 60 - 30);
    assertThat(end.path("outbound").asInt()).isEqualTo(1360 * 60);
    assertThat(end.path("roundTrip").asInt()).isEqualTo(1320 * 60);
    assertThat(end.path("usualChanges").asInt()).isZero();
    assertThat(end.path("usualLast").asInt()).isEqualTo(1360 * 60);
    clock.set(NOON.plusSeconds(60));
    var again = contracts.capture("odpt-reach-again", () -> get(between(BORDER, BORDER))).value();
    assertThat(again.getBody().path("stations")).isEqualTo(body.path("stations"));
  }

  @Test
  void theFirstQuestionOfADayFindsTheTimetablesRead(
      @Autowired QueryContracts contracts, @Autowired ReachWarmup warmup) throws Exception {
    load("Odakyu", "Tama", TAMA, STOPS);
    var newDay = Instant.parse("2026-12-23T18:00:00Z");
    for (var now : List.of(NOON, newDay)) {
      clock.set(now);
      warmup.load();
      var body =
          contracts
              .capture("odpt-reach-again", () -> get(between(BORDER, BORDER) + "&time=43200"))
              .value()
              .getBody();
      assertThat(body.path("stations").size()).isEqualTo(STOPS.size());
    }
  }

  @Test
  void aBrokenTimetableIsReadAgainOnTheNextTurn(@Autowired ReachWarmup warmup) throws IOException {
    load("Odakyu", "Tama", TAMA, STOPS);
    clock.set(NOON);
    publish("broken1", "unknown");
    assertThatThrownBy(warmup::load).isInstanceOf(IllegalArgumentException.class);
    publish("broken1", "source\t시각표\thttps://example.invalid/by\thttps://example.invalid/page");
    warmup.load();
    assertThat(get(between(BORDER, BORDER)).getBody().path("stations").size())
        .isEqualTo(STOPS.size());
  }

  @Test
  void theTurnReadsOffTheSchedulerAndABrokenOneLeavesTheNextFree(
      @Autowired QueryContracts contracts, @Autowired ReachWarmup warmup) throws Exception {
    load("Odakyu", "Tama", TAMA, STOPS);
    clock.set(NOON);
    publish("broken1", "unknown");
    var broken = warmup.start();
    assertThat(broken).isNotNull();
    broken.join();
    publish("broken1", "source\t시각표\thttps://example.invalid/by\thttps://example.invalid/page");
    var turn = warmup.start();
    assertThat(turn).isNotNull();
    turn.join();
    var body =
        contracts
            .capture("odpt-reach-again", () -> get(between(BORDER, BORDER) + "&time=43200"))
            .value()
            .getBody();
    assertThat(body.path("stations").size()).isEqualTo(STOPS.size());
    warmup.run();
  }

  @Test
  void oneNetworkWithTheOpenTimetables() throws IOException {
    load("Odakyu", "Tama", TAMA, STOPS);
    publish(
        "open1",
        "source\t自由な市電\thttps://example.invalid/by\thttps://example.invalid/page",
        "line\ttram\t0",
        "day\t2026-12-23\t1",
        "day\t2026-12-24\t2",
        "node\t" + END + "\ttram\t1",
        "node\tx\ttram\t2",
        "node\ty\ttram\t3",
        "path\t0\t1\ttram|" + END + "|x",
        "path\t0\t2\ttram|" + END + "|y",
        "kind\t1\t各停",
        "leg\t48000\t48300\t1\t0\t1\t1\t1",
        "leg\t48000\t48300\t2\t1\t2\t1\t1");
    clock.set(NOON);
    var body = get(between(BORDER, BORDER)).getBody();
    assertThat(body.at("/stations/x/arrival").asInt()).isEqualTo(48300);
    assertThat(body.at("/stations/x/changes").asInt()).isEqualTo(1);
    assertThat(body.at("/stations/x/light").asString()).isEqualTo("dusk");
    assertThat(body.at("/stations").has("y")).isFalse();
    assertThat(body.at("/sources/0/credit").asString()).isEqualTo("自由な市電");
    assertThat(body.at("/sources/0/page").asString()).isEqualTo("https://example.invalid/page");
    assertThat(body.path("sources").size()).isEqualTo(2);
  }

  @Test
  void jrEastAnswersUntilItsPeriodEnds() {
    String line = "02e44a031f";
    var path = TrainRoute.path(line);
    int at = path.indexOf("s003728");
    var stops = path.subList(at, at + 3);
    load("JR-East", "ChuoSobuLocal", line, stops);
    String query = between(stops.getFirst(), stops.getFirst());
    clock.set(FeedPolicy.STATION_END.minusSeconds(3600));
    var body = get(query).getBody();
    assertThat(body.path("stations").propertyNames()).containsExactlyInAnyOrderElementsOf(stops);
    assertThat(body.at("/sources/0/credit").asString()).isEqualTo("JR-East credit");
    clock.set(FeedPolicy.STATION_END);
    var after = get(query).getBody();
    for (String part : List.of("stations", "tracks", "lines", "sources"))
      assertThat(after.path(part).size()).as(part).isZero();
  }

  @Test
  void limitedTimetablesAreGoneWhenTheirPeriodEnds() {
    load("Odakyu", "Tama", TAMA, STOPS);
    clock.set(FeedPolicy.STATION_END.minusSeconds(3600));
    assertThat(get(between(BORDER, BORDER)).getBody().path("stations").size())
        .isEqualTo(STOPS.size());
    clock.set(FeedPolicy.STATION_END);
    assertThat(get(between(BORDER, BORDER)).getBody().path("stations").size()).isZero();
  }

  @Test
  void refusesWithoutAPassAndOutsideItsLimits() {
    clock.set(NOON);
    String query = between(BORDER, BORDER);
    assertThat(get(query, null).getStatusCode().value()).isEqualTo(401);
    for (String wrong :
        List.of(
            "&time=-1", "&time=97200", "&dwell=-1", "&dwell=28801", "&access=3601", "&access=x"))
      assertThat(get(query + wrong).getStatusCode().value()).as(wrong).isEqualTo(400);
    assertThat(get("origin=" + BORDER).getStatusCode().value()).isEqualTo(400);
  }

  @Test
  void onlyNewQuestionsCountAgainstTheMinute() {
    load("Odakyu", "Tama", TAMA, STOPS);
    clock.set(NOON);
    for (int i = 0; i < ReachService.PER_MINUTE + 5; i++)
      assertThat(get(between(BORDER, BORDER)).getStatusCode().value()).isEqualTo(200);
    int last = 200;
    for (int i = 1; i <= ReachService.PER_MINUTE; i++)
      last = get(between(BORDER, BORDER) + "&dwell=" + i).getStatusCode().value();
    assertThat(last).isEqualTo(503);
    clock.set(NOON.plusSeconds(60));
    assertThat(get(between(BORDER, BORDER) + "&dwell=900").getStatusCode().value()).isEqualTo(200);
  }
}
