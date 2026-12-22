package com.haroya.road.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.ProfileReview;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.record.api.PublicRecords;
import com.haroya.road.season.fixture.BadgeFixture;
import com.haroya.road.showcase.fixture.WinterFixture;
import com.haroya.road.sighting.fixture.SightingFixture;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class ProfileApiTest {
  private static final Instant NOW = Instant.parse("2026-12-01T18:00:00.123456Z");
  private static final String RECORD =
      """
      {"ridden":["jr-miyajima|miyajimaguchi-pier|miyajima-pier"],"visited":["miyajima-pier"],
       "journeys":[{"day":"2026-12-02"},{"day":"2024-02-29"}],"updatedAt":"%s"}
      """
          .formatted(NOW);
  @MockitoSpyBean DeviceDirectory directory;
  @MockitoSpyBean PublicRecords records;
  @Autowired ProfileReview review;
  @Autowired TransactionTemplate tx;
  @Autowired QueryContracts contracts;
  @Autowired JsonMapper json;
  @Autowired JdbcTemplate jdbc;
  @Autowired TestClock clock;
  private DeviceFixture devices;
  private RestClient client;
  private Member author;

  private record Member(String bearer, String mark, UUID id) {}

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(NOW);
    devices = new DeviceFixture(jdbc);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    author = register("author");
  }

  @AfterEach
  void cleanup() {
    if (author != null) {
      withdraw();
      BadgeFixture.cleanup(jdbc, author.id());
      WinterFixture.cleanup(jdbc, author.id());
      SightingFixture.cleanup(jdbc, author.id());
    }
    devices.close();
  }

  @Test
  void meAfterRename() {
    rename(" Ｔaro ");
    assertResponse(
        get("/api/me", author.bearer()),
        200,
        """
        {"nickname":"Ｔaro","mark":"%s","recordPublic":false,"recordUpdatedAt":null}
        """
            .formatted(author.mark()));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"Basic token", "Bearer invalid"})
  void rejectsMissingAndMalformedCredentials(String header) throws Exception {
    assertResponse(
        contracts.capture("profile-me-unauthorized", () -> get("/api/me", header)).value(),
        401,
        "{\"error\":\"unauthorized\"}");
  }

  @Test
  void rejectsUnknownCredentials() throws Exception {
    String header = "Bearer " + UUID.randomUUID();
    assertResponse(
        contracts.capture("profile-me-unknown", () -> get("/api/me", header)).value(),
        401,
        "{\"error\":\"unauthorized\"}");
  }

  @Test
  void publicationAndWithdrawalChangeBothProfilesImmediately() throws Exception {
    assertPrivate();
    publish();
    assertPublic();
    withdraw();
    assertPrivate();
  }

  private void assertPrivate() throws Exception {
    assertResponse(
        me("absent"),
        200,
        """
        {"nickname":"author","mark":"%s","recordPublic":false,"recordUpdatedAt":null}
        """
            .formatted(author.mark()));
    assertPerson(person("private-anonymous", null), false, "null");
    assertPerson(person("private", author.bearer()), true, "null");
  }

  private void assertPublic() throws Exception {
    assertResponse(
        me("public"),
        200,
        """
        {"nickname":"author","mark":"%s","recordPublic":true,"recordUpdatedAt":"%s"}
        """
            .formatted(author.mark(), NOW));
    assertPerson(person("anonymous", null), false, RECORD);
    assertPerson(person("known", author.bearer()), true, RECORD);
  }

  @Test
  void visitorSeesOnlyPublishedSummariesUntilWithdrawal() throws Exception {
    var visitor = register("visitor");
    SightingFixture.approve(jdbc, author.id());
    assertPerson(person("private", visitor.bearer()), false, "null");
    publish();
    assertResponse(
        person("known", visitor.bearer()),
        200,
        """
        {"nickname":"author","mark":"%s","mine":false,"record":%s,"sightings":1}
        """
            .formatted(author.mark(), RECORD));
    addBadgeAndCover();
    assertSummaries(person("summary", visitor.bearer()));
    withdraw();
    assertPerson(person("private", visitor.bearer()), false, "null");
  }

  private void addBadgeAndCover() {
    clock.set(Instant.parse("2026-12-31T15:00:00Z"));
    BadgeFixture.complete(jdbc, author.id(), "2026-12", "2026-12-distance");
    BadgeFixture.complete(jdbc, author.id(), "2027-01", "2027-01-distance");
    WinterFixture.feature(jdbc, author.id());
  }

  private void assertSummaries(ResponseEntity<JsonNode> response) {
    assertResponse(
        response,
        200,
        """
        {"nickname":"author","mark":"%s","mine":false,"record":%s,"sightings":1,
         "badges":[{"month":"2026-12","questId":"2026-12-distance","title":"100km乗る"}],
         "cards":{"stations":[],"featured":"winter-2026",
          "winter":{"eventId":"winter-2026","version":1,"count":5,"participants":1,"final":false}}}
        """
            .formatted(author.mark(), RECORD));
  }

  @Test
  void registeredVisitorAndUnknownTokenSeeOnlyPublicFields() throws Exception {
    var visitor = register("visitor");
    publish();
    assertPerson(person("known", visitor.bearer()), false, RECORD);
    assertPerson(person("unknown", "Bearer " + UUID.randomUUID()), false, RECORD);
  }

  private void rename(String nickname) {
    var renamed =
        client
            .patch()
            .uri("/api/devices/me")
            .header(HttpHeaders.AUTHORIZATION, author.bearer())
            .body(Map.of("nickname", nickname))
            .retrieve()
            .toBodilessEntity();
    assertThat(renamed.getStatusCode().value()).isEqualTo(200);
  }

  private void setHidden(boolean hidden) {
    tx.executeWithoutResult(status -> review.setHidden(author.mark(), hidden));
  }

  @Test
  void hiddenProfileLooksMissingBeforeAnyRecordRead() throws Exception {
    var visitor = register("visitor");
    publish();
    setHidden(true);
    assertResponse(person("missing", visitor.bearer()), 404, "{\"error\":\"not_found\"}");
    assertResponse(person("hidden-anonymous", null), 404, "{\"error\":\"not_found\"}");
    assertPerson(person("known", author.bearer()), true, RECORD);
    setHidden(false);
    assertPerson(person("known", visitor.bearer()), false, RECORD);
  }

  @Test
  void hiddenOwnerCanRenameAndWithdraw() throws Exception {
    publish();
    setHidden(true);
    assertThat(me("public").getBody().get("nickname").asString()).isEqualTo("author");
    withdraw();
    assertThat(me("absent").getBody().get("recordPublic").asBoolean()).isFalse();
    rename("renamed");
    assertThat(me("absent").getBody().get("nickname").asString()).isEqualTo("renamed");
    assertResponse(person("hidden-anonymous", null), 404, "{\"error\":\"not_found\"}");
    setHidden(false);
    assertThat(person("private-anonymous", null).getBody().get("nickname").asString())
        .isEqualTo("renamed");
  }

  @Test
  void emptyPublicationRemainsPublic() throws Exception {
    upload(Map.of("ridden", new String[0], "visited", new String[0]));
    assertThat(me("public").getBody().get("recordPublic").asBoolean()).isTrue();
    assertPerson(
        person("anonymous", null),
        false,
        """
        {"ridden":[],"visited":[],"journeys":[],"updatedAt":"%s"}
        """
            .formatted(NOW));
  }

  @Test
  void maximumMapUsesTheSameSummaryAndContentQueries() throws Exception {
    var hops = new ArrayList<String>();
    var stations = new ArrayList<String>();
    for (int i = 0; i < 12000; i++) hops.add("0123456789|s%06d|s%06d".formatted(i, i + 1));
    for (int i = 0; i < 10000; i++) stations.add("s%06d".formatted(i));
    upload(Map.of("ridden", hops, "visited", stations));
    assertThat(me("public").getBody().get("recordUpdatedAt").asString()).isEqualTo(NOW.toString());
    var record = person("known", author.bearer()).getBody().get("record");
    assertThat(record.get("ridden")).isEqualTo(json.valueToTree(hops));
    assertThat(record.get("visited")).isEqualTo(json.valueToTree(stations));
  }

  @Test
  void missingAndPaddedMarksAreNotFound() throws Exception {
    for (var mark : new String[] {"0000000000000000", author.mark() + " "}) {
      assertResponse(
          contracts
              .capture("profile-person-missing", () -> get("/api/people/" + mark, author.bearer()))
              .value(),
          404,
          "{\"error\":\"not_found\"}");
    }
  }

  @Test
  void blockHidesOnlyTheTargetAndUsesTheMissingPersonResponse() throws Exception {
    var visitor = register("visitor");
    publish();
    SightingFixture.approve(jdbc, author.id());
    addBadgeAndCover();
    var path = "/api/people/" + author.mark() + "/block";
    try {
      var result =
          client
              .put()
              .uri(path)
              .header(HttpHeaders.AUTHORIZATION, visitor.bearer())
              .retrieve()
              .toBodilessEntity();
      assertThat(result.getStatusCode().value()).isEqualTo(204);
      assertResponse(person("blocked", visitor.bearer()), 404, "{\"error\":\"not_found\"}");
      assertSummaries(get("/api/people/" + author.mark(), null));
      assertResponse(
          get("/api/people/" + visitor.mark(), author.bearer()),
          200,
          """
          {"nickname":"visitor","mark":"%s","mine":false,"record":null}
          """
              .formatted(visitor.mark()));
      setHidden(true);
      assertResponse(person("missing", visitor.bearer()), 404, "{\"error\":\"not_found\"}");
      setHidden(false);
      assertResponse(person("blocked", visitor.bearer()), 404, "{\"error\":\"not_found\"}");
      setHidden(true);
    } finally {
      var removed =
          client
              .delete()
              .uri(path)
              .header(HttpHeaders.AUTHORIZATION, visitor.bearer())
              .retrieve()
              .toBodilessEntity();
      assertThat(removed.getStatusCode().value()).isEqualTo(204);
    }
    assertResponse(person("missing", visitor.bearer()), 404, "{\"error\":\"not_found\"}");
    setHidden(false);
    assertSummaries(person("summary", visitor.bearer()));
  }

  @Test
  void meSeesWithdrawalCommittedBeforeTheSummaryRead() {
    publish();
    doAnswer(
            call -> {
              withdraw();
              return call.callRealMethod();
            })
        .when(records)
        .summary(any());
    assertResponse(
        get("/api/me", author.bearer()),
        200,
        """
        {"nickname":"author","mark":"%s","recordPublic":false,"recordUpdatedAt":null}
        """
            .formatted(author.mark()));
  }

  @Test
  void personSeesWithdrawalCommittedBeforeTheMarkLookup() throws Exception {
    var visitor = register("visitor");
    publish();
    doAnswer(
            call -> {
              withdraw();
              return call.callRealMethod();
            })
        .when(directory)
        .visibleProfile(eq(author.mark()), any());
    assertPerson(get("/api/people/" + author.mark(), visitor.bearer()), false, "null");
  }

  @Test
  void personKeepsTheMarkSnapshotWhenWithdrawalCommitsBeforeTheRecordRead() throws Exception {
    var visitor = register("visitor");
    publish();
    SightingFixture.approve(jdbc, author.id());
    addBadgeAndCover();
    doAnswer(
            call -> {
              var found = call.callRealMethod();
              withdraw();
              return found;
            })
        .doCallRealMethod()
        .when(directory)
        .visibleProfile(eq(author.mark()), any());
    String path = "/api/people/" + author.mark();
    assertSummaries(get(path, visitor.bearer()));
    assertPerson(get(path, visitor.bearer()), false, "null");
  }

  private ResponseEntity<JsonNode> me(String scenario) throws Exception {
    return contracts
        .capture("profile-me-" + scenario, () -> get("/api/me", author.bearer()))
        .value();
  }

  private ResponseEntity<JsonNode> person(String scenario, String header) throws Exception {
    return contracts
        .capture("profile-person-" + scenario, () -> get("/api/people/" + author.mark(), header))
        .value();
  }

  private void assertPerson(ResponseEntity<JsonNode> response, boolean mine, String record) {
    assertResponse(
        response,
        200,
        """
        {"nickname":"author","mark":"%s","mine":%s,"record":%s}
        """
            .formatted(author.mark(), mine, record));
  }

  private void publish() {
    upload(
        json.readTree(
            """
        {"ridden":["jr-miyajima|miyajimaguchi-pier|miyajima-pier"],"visited":["miyajima-pier"],
         "journeys":[{"day":"2024-02-29","km":4},{"day":"2026-12-02"},{"day":"2024-02-29"}]}
        """));
  }

  private void upload(Object body) {
    var result =
        client
            .put()
            .uri("/api/me/record")
            .header(HttpHeaders.AUTHORIZATION, author.bearer())
            .body(body)
            .retrieve()
            .toBodilessEntity();
    assertThat(result.getStatusCode().value()).isEqualTo(200);
  }

  private void withdraw() {
    var result =
        client
            .delete()
            .uri("/api/me/record")
            .header(HttpHeaders.AUTHORIZATION, author.bearer())
            .retrieve()
            .toBodilessEntity();
    assertThat(result.getStatusCode().value()).isEqualTo(204);
  }

  private Member register(String nickname) throws Exception {
    var issued =
        client
            .post()
            .uri("/api/devices")
            .body(Map.of("nickname", nickname))
            .retrieve()
            .body(JsonNode.class);
    String token = issued.get("token").asString();
    var hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    return new Member("Bearer " + token, issued.get("mark").asString(), devices.idFor(hash));
  }

  private ResponseEntity<JsonNode> get(String path, String header) {
    var request = client.get().uri(path);
    if (header != null) request.header(HttpHeaders.AUTHORIZATION, header);
    return request.retrieve().toEntity(JsonNode.class);
  }

  private void assertResponse(ResponseEntity<JsonNode> response, int status, String body) {
    assertThat(response.getStatusCode().value()).isEqualTo(status);
    assertThat(response.getBody()).isEqualTo(json.readTree(body));
  }
}
