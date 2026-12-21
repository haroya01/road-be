package com.haroya.road.season;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.data.Offset.offset;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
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
        List.of("/rankings?month=" + MONTH, "/rankings?category=stations&month=" + MONTH)) {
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
      var issued =
          client
              .post()
              .uri("/devices")
              .body(Map.of("nickname", name))
              .retrieve()
              .body(JsonNode.class);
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
