package com.haroya.road.note;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.ProfileReview;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.fixture.ReportFixture;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import com.haroya.road.support.TestS3;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class CardListTest {
  private static final Instant NOW = Instant.parse("2027-01-01T00:00:00.123Z");
  private static final String STATION = "/stations/s000001/cards";
  private static final String NEW = "/cards/stories?sort=new";
  private static final String POPULAR = "/cards/stories?sort=popular";
  @Autowired JdbcTemplate jdbc;
  @Autowired TestClock clock;
  @Autowired QueryContracts contracts;
  @Autowired TransactionTemplate transactions;
  @Autowired ReportIntake reports;
  @Autowired TestS3 s3;
  @Autowired JsonMapper json;
  @MockitoSpyBean DeviceDirectory directory;
  private RestClient client;
  private DeviceFixture devices;
  private final List<User> users = new ArrayList<>();
  private User writer;
  private User reader;

  record User(UUID id, String mark, String token) {
    String cards() {
      return "/people/" + mark + "/cards";
    }
  }

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(NOW);
    devices = new DeviceFixture(jdbc);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api")
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    writer = register("writer");
    reader = register("reader");
  }

  private User register(String name) throws Exception {
    var issued = DeviceFixture.issue(jdbc, name);
    String token = issued.path("token").asString();
    byte[] hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(UTF_8));
    devices.track(hash);
    var user = new User(devices.idFor(hash), issued.path("mark").asString(), token);
    users.add(user);
    return user;
  }

  @AfterEach
  void cleanup() {
    ReportFixture.cleanup(jdbc, reader.id());
    jdbc.update("delete from blocks where blocker=uuid_to_bin(?)", reader.id().toString());
    for (var user : users)
      jdbc.update("delete from cards where author=uuid_to_bin(?)", user.id().toString());
    devices.close();
  }

  private long card(User user) {
    return card(user, "station", "s000001", NOW);
  }

  private long card(User user, String kind, String station, Instant time) {
    return transactions.execute(
        status -> {
          jdbc.update(
              """
          insert into cards(author,request_hash,fingerprint,kind,set_label,station_id,show_photos,back_photo_count,publish_at)
          values(uuid_to_bin(?),random_bytes(32),random_bytes(32),?,'東京',?,false,0,?)
          """,
              user.id().toString(),
              kind,
              station,
              LocalDateTime.ofInstant(time, ZoneOffset.UTC));
          return jdbc.queryForObject("select last_insert_id()", Long.class);
        });
  }

  private void like(User user, long id) {
    jdbc.update(
        "insert into card_likes(card_id,device_id) values(?,uuid_to_bin(?))",
        id,
        user.id().toString());
  }

  private ResponseEntity<JsonNode> get(User user, String path) {
    var request = client.get().uri(path);
    if (user != null) request.headers(h -> h.setBearerAuth(user.token()));
    return request.retrieve().toEntity(JsonNode.class);
  }

  private static JsonNode page(ResponseEntity<JsonNode> response, Long... ids) {
    assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(200);
    var body = response.getBody();
    assertThat(body.path("items").isArray()).isTrue();
    assertThat(body.path("items"))
        .extracting(item -> item.path("id").asLong())
        .containsExactly(ids);
    return body;
  }

  @Test
  void emptyListsAndSingleCardAtPublication() {
    long id = card(writer);
    clock.set(NOW.minusMillis(1));
    assertThat(page(get(writer, STATION)).path("total").asLong()).isZero();
    page(get(writer, writer.cards()));
    clock.set(NOW);
    var station = page(get(null, STATION), id);
    assertThat(station.path("total").isIntegralNumber()).isTrue();
    assertThat(station.path("total").asInt()).isOne();
    assertThat(station.path("nextCursor").isNull()).isTrue();
    var person = page(get(writer, writer.cards()), id);
    assertThat(person.has("total")).isFalse();
    assertThat(person.path("items")).isEqualTo(station.path("items"));
    var item = person.path("items").get(0);
    assertThat(item.path("backPhotoUrls")).isEqualTo(json.createArrayNode());
    assertThat(item.path("likedByMe").booleanValue()).isFalse();
    assertThat(item.path("likeCount").asInt()).isZero();
  }

  @Test
  void returnsOnlyPublicFieldsAndFixedPhotoPathsWithViewerLikes() throws Exception {
    long id = card(writer);
    jdbc.update("update cards set show_photos=true,back_photo_count=2,message='旅' where id=?", id);
    like(reader, id);
    like(register("other"), id);
    int reads = s3.reads();
    for (String path : List.of(STATION, writer.cards(), NEW, POPULAR)) {
      assertThat(page(get(reader, path), id).path("items").get(0))
          .isEqualTo(
              json.readTree(
                  """
          {"id":%1$d,"kind":"station","setLabel":"東京","message":"旅",
           "author":{"mark":"%2$s","name":"writer"},"likeCount":2,"likedByMe":true,
           "thumbUrl":"/api/cards/%1$d/thumb","imageUrl":"/api/cards/%1$d/image",
           "backPhotoUrls":["/api/cards/%1$d/back/0","/api/cards/%1$d/back/1"]}
          """
                      .formatted(id, writer.mark())));
      var item = page(get(null, path), id).path("items").get(0);
      assertThat(item.path("likedByMe").booleanValue()).isFalse();
      assertThat(item.path("likeCount").asInt()).isEqualTo(2);
    }
    assertThat(s3.reads()).isEqualTo(reads);
  }

  @Test
  void onlyStationGuestbookCardsCountAtTheExactStation() {
    long id = card(writer);
    long story = card(writer, "story", "s000001", NOW);
    long other = card(writer, "station", "s000002", NOW);
    long month = card(writer, "month", null, NOW);
    long mine = card(reader);
    assertThat(page(get(reader, STATION), mine, id).path("total").asInt()).isEqualTo(2);
    page(get(reader, writer.cards()), month, other, story, id);
    page(get(reader, reader.cards()), mine);
  }

  @Test
  void exclusionsPrecedePageLimitsAndStationTotal() throws Exception {
    var blocked = register("blocked");
    client
        .put()
        .uri("/people/{mark}/block", blocked.mark())
        .headers(h -> h.setBearerAuth(reader.token()))
        .retrieve()
        .toBodilessEntity();
    var ids = new ArrayList<Long>();
    for (int i = 0; i < 11; i++) ids.addFirst(card(writer));
    var profileIds = new ArrayList<>(ids);
    profileIds.addFirst(card(writer, "station", "s000002", NOW));
    ids.addFirst(card(reader));
    like(reader, ids.get(1));
    like(writer, ids.getFirst());
    card(blocked);
    long hidden = card(writer);
    jdbc.update("update cards set moderation_hidden=true where id=?", hidden);
    long reported = card(writer);
    transactions.executeWithoutResult(
        s ->
            reports.accept(
                reader.id(), ReportIntake.Kind.CARD, Long.toString(reported), "spam", null));
    card(writer, "station", "s000001", NOW.plusMillis(1));
    var station =
        page(
            contracts.capture("note-list-station", () -> get(reader, STATION)).value(),
            ids.toArray(Long[]::new));
    assertThat(station.path("total").asInt()).isEqualTo(12);
    assertThat(station.path("nextCursor").isNull()).isTrue();
    assertThat(station.at("/items/0/author/mark").asString()).isEqualTo(reader.mark());
    assertThat(station.at("/items/0/likedByMe").booleanValue()).isFalse();
    assertThat(station.at("/items/1/author/mark").asString()).isEqualTo(writer.mark());
    assertThat(station.at("/items/1/likedByMe").booleanValue()).isTrue();
    var person =
        page(
            contracts.capture("note-list-person", () -> get(reader, writer.cards())).value(),
            profileIds.toArray(Long[]::new));
    assertThat(person.path("nextCursor").isNull()).isTrue();
    page(get(reader, blocked.cards()));
    for (String sort : List.of("new", "popular")) {
      var response =
          contracts
              .capture("note-stories-" + sort, () -> get(reader, "/cards/stories?sort=" + sort))
              .value();
      var expected = new ArrayList<>(profileIds);
      if (sort.equals("popular")) expected.addFirst(expected.remove(1));
      var stories = page(response, expected.toArray(Long[]::new));
      assertThat(stories.has("total")).isFalse();
      assertThat(stories.path("nextCursor").isNull()).isTrue();
    }
    assertThat(get(null, STATION).getBody().path("total").asInt()).isEqualTo(14);
    jdbc.update("update cards set moderation_hidden=false where id=?", hidden);
    assertThat(get(reader, STATION).getBody().path("total").asInt()).isEqualTo(13);
    assertThat(get(reader, NEW).getBody().at("/items/0/id").asLong()).isEqualTo(hidden);
    assertThat(get(reader, POPULAR).getBody().at("/items/1/id").asLong()).isEqualTo(hidden);
  }

  @ParameterizedTest
  @ValueSource(strings = {NEW, POPULAR})
  void storiesSwitchDaysAtTokyoMidnightAndIncludeOnlyPublishedCards(String path) {
    Instant midnight = Instant.parse("2026-12-31T15:00:00Z");
    long yesterday = card(writer, "station", "s000001", midnight.minusMillis(1));
    long month = card(writer, "month", null, midnight);
    long trip = card(writer, "trip", null, midnight.plusMillis(1));
    long mine = card(reader, "line", null, midnight);
    clock.set(midnight.minusMillis(1));
    page(get(reader, path), yesterday);
    clock.set(midnight);
    page(get(reader, path), month);
    page(get(null, path), mine, month);
    clock.set(midnight.plusMillis(1));
    page(get(reader, path), trip, month);
    clock.set(midnight.plusSeconds(86400));
    assertThat(page(get(reader, path)).path("nextCursor").isNull()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {NEW, POPULAR})
  void storyCursorsAdvanceAcrossTiesAndExpireAtMidnight(String path) {
    var ids = new ArrayList<Long>();
    for (int i = 0; i < 25; i++) ids.addFirst(card(writer));
    ids.forEach(id -> like(reader, id));
    var first = page(get(reader, path), ids.subList(0, 12).toArray(Long[]::new));
    String cursor = first.path("nextCursor").asString();
    jdbc.update("delete from cards where id=?", ids.get(11));
    var second =
        page(get(reader, path + "&cursor=" + cursor), ids.subList(12, 24).toArray(Long[]::new));
    String next = second.path("nextCursor").asString();
    assertThat(next).isNotEmpty().isNotEqualTo(cursor);
    assertThat(
            page(get(reader, path + "&cursor=" + next), ids.getLast()).path("nextCursor").isNull())
        .isTrue();
    clock.set(NOW.plusSeconds(86400));
    long tomorrow = card(writer, "day", null, NOW.plusSeconds(86400));
    page(get(reader, path), tomorrow);
    assertThat(page(get(reader, path + "&cursor=" + cursor)).path("nextCursor").isNull()).isTrue();
  }

  @Test
  void popularKeepsUnlikedCardsAndCountsOnlyMatchingLikes() {
    long liked = card(writer);
    long empty = card(writer);
    like(writer, liked);
    for (User viewer : new User[] {reader, null}) {
      var stories = page(get(viewer, POPULAR), liked, empty);
      assertThat(stories.at("/items/0/likeCount").asLong()).isOne();
      assertThat(stories.at("/items/1/likeCount").asLong()).isZero();
      assertThat(stories.at("/items/0/likedByMe").booleanValue()).isFalse();
      assertThat(stories.at("/items/1/likedByMe").booleanValue()).isFalse();
    }
  }

  @Test
  void popularSeeksFromReturnedCountEvenWhenTheBoundaryLosesItsLike() throws Exception {
    long tail = card(writer);
    long boundary = card(writer);
    like(reader, boundary);
    var ids = new ArrayList<Long>();
    ids.add(boundary);
    for (int i = 0; i < 11; i++) {
      long id = card(writer);
      ids.addFirst(id);
      like(reader, id);
    }
    long older = card(writer, "winter", null, NOW.minusMillis(1));
    var write = new TransactionTemplate(transactions.getTransactionManager());
    write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    doAnswer(
            invocation -> {
              write.executeWithoutResult(
                  status -> jdbc.update("delete from card_likes where card_id=?", boundary));
              return invocation.callRealMethod();
            })
        .doCallRealMethod()
        .when(directory)
        .findAll(any());
    var first = page(get(reader, POPULAR), ids.toArray(Long[]::new));
    String cursor = first.path("nextCursor").asString();
    assertThat(first.at("/items/11/likeCount").asInt()).isOne();
    like(register("another"), tail);
    var second = page(get(reader, POPULAR + "&cursor=" + cursor), tail, older);
    assertThat(second.at("/items/0/likeCount").asInt()).isOne();
    assertThat(second.path("nextCursor").isNull()).isTrue();
    page(get(reader, NEW), ids.toArray(Long[]::new));
    page(get(reader, "/cards/stories"), ids.toArray(Long[]::new));
  }

  @Test
  void storiesRejectUnknownSortAndMismatchedOrMalformedCursors() {
    long oldest = card(writer);
    for (int i = 0; i < 12; i++) card(writer);
    String popular = get(reader, POPULAR).getBody().path("nextCursor").asString();
    page(get(reader, POPULAR + "&cursor=" + popular), oldest);
    String newest = get(reader, NEW).getBody().path("nextCursor").asString();
    for (String path :
        List.of(
            "/cards/stories?sort=other",
            NEW + "&cursor=" + popular,
            POPULAR + "&cursor=" + newest,
            POPULAR + "&cursor=",
            POPULAR + "&cursor=-1." + newest,
            POPULAR + "&cursor=00." + newest,
            POPULAR + "&cursor=9223372036854775808." + newest,
            NEW + "&cursor=broken")) {
      var response = get(reader, path);
      assertThat(response.getStatusCode().value()).isEqualTo(400);
      assertThat(response.getBody().path("error").asString()).isEqualTo("invalid_card");
    }
  }

  @Test
  void tiedPublicationUsesExclusiveCursorEvenAfterWithdrawal() {
    var ids = new ArrayList<Long>();
    for (int i = 0; i < 12; i++) ids.addFirst(card(writer));
    long last = card(writer, "station", "s000001", NOW.minusMillis(1));
    var first = page(get(reader, STATION), ids.toArray(Long[]::new));
    assertThat(first.path("total").asInt()).isEqualTo(13);
    var profile = page(get(reader, writer.cards()), ids.toArray(Long[]::new));
    assertThat(first.path("nextCursor").isString()).isTrue();
    String station = STATION + "?cursor=" + first.path("nextCursor").asString();
    String person = writer.cards() + "?cursor=" + profile.path("nextCursor").asString();
    jdbc.update("delete from cards where id=?", ids.getLast());
    assertThat(page(get(reader, station), last).path("total").asInt()).isEqualTo(12);
    assertThat(page(get(reader, person), last).path("nextCursor").isNull()).isTrue();
    jdbc.update("delete from cards where id=?", last);
    assertThat(page(get(reader, station)).path("total").asInt()).isEqualTo(11);
    assertThat(page(get(reader, person)).path("nextCursor").isNull()).isTrue();
  }

  @Test
  void thirteenEqualTimesDoNotSkipTheOldestId() {
    long oldest = card(writer);
    for (int i = 0; i < 12; i++) card(writer);
    for (String path : List.of(STATION, writer.cards())) {
      var first = get(null, path).getBody();
      assertThat(first.path("items")).hasSize(12);
      var tail = page(get(null, path + "?cursor=" + first.path("nextCursor").asString()), oldest);
      assertThat(tail.path("nextCursor").isNull()).isTrue();
    }
  }

  @Test
  void ownerAndPublicPagesKeepTheirBoundariesWhenTheLastItemIsDeleted() {
    long oldest = card(writer);
    var ids = new ArrayList<Long>();
    for (int i = 0; i < 12; i++) ids.addFirst(card(writer));
    String shared = "/cards/mine/shared";
    var owner = page(get(writer, shared), ids.toArray(Long[]::new));
    var station = page(get(reader, STATION), ids.toArray(Long[]::new));
    var cursor = owner.path("nextCursor").asString();
    assertThat(cursor).isNotBlank().isEqualTo(station.path("nextCursor").asString());

    jdbc.update("delete from cards where id=?", ids.getLast());
    var tail = page(get(writer, shared + "?cursor=" + cursor), oldest);
    assertThat(tail.path("nextCursor").isNull()).isTrue();
    var visible = page(get(reader, STATION + "?cursor=" + cursor), oldest);
    assertThat(visible.path("total").asInt()).isEqualTo(12);
    assertThat(visible.path("nextCursor").isNull()).isTrue();
  }

  @Test
  void scheduledAndHiddenCardsRemainOwnerOnly() {
    long published = card(writer);
    like(reader, published);
    long hidden = card(writer);
    jdbc.update("update cards set moderation_hidden=true where id=?", hidden);
    long scheduled = card(writer, "station", "s000001", NOW.plusSeconds(1));
    var owner = page(get(writer, "/cards/mine/shared"), scheduled, hidden, published);
    assertThat(owner.at("/items/0/status").asString()).isEqualTo("scheduled");
    assertThat(owner.at("/items/1/hidden").asBoolean()).isTrue();
    assertThat(owner.at("/items/2/likeCount").asLong()).isOne();
    assertThat(page(get(reader, STATION), published).path("total").asInt()).isOne();
    page(get(reader, writer.cards()), published);
    page(get(reader, "/cards/mine/shared"));
  }

  @Test
  void hiddenProfileMasksAuthorNameAndIsUnavailableToOthers(@Autowired ProfileReview profiles) {
    long id = card(writer);
    transactions.executeWithoutResult(s -> profiles.setHidden(writer.mark(), true));
    assertThat(page(get(reader, STATION), id).at("/items/0/author/name").asString())
        .isEqualTo("匿名");
    assertThat(get(reader, writer.cards()).getStatusCode().value()).isEqualTo(404);
    assertThat(get(null, "/people/unknown/cards").getStatusCode().value()).isEqualTo(404);
    page(get(writer, writer.cards()), id);
  }

  @Test
  void simultaneousWithdrawalKeepsLikesAndTotalInThePageSnapshot() {
    long id = card(writer);
    like(reader, id);
    var write = new TransactionTemplate(transactions.getTransactionManager());
    write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    doAnswer(
            invocation -> {
              write.executeWithoutResult(status -> jdbc.update("delete from cards where id=?", id));
              return invocation.callRealMethod();
            })
        .doCallRealMethod()
        .when(directory)
        .findAll(any());
    var first = page(get(reader, STATION), id);
    assertThat(first.at("/items/0/likedByMe").booleanValue()).isTrue();
    assertThat(first.path("total").asInt()).isOne();
    assertThat(page(get(reader, STATION)).path("total").asInt()).isZero();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "12",
        "invalid",
        "9999999999999999999999999999999999",
        "AAAAAAAAAAAAAAAAAAAAAA",
        "......................",
        "_____________________w"
      })
  void rejectsMalformedCursor(String cursor) {
    for (String path : List.of(STATION, writer.cards())) {
      var response = get(reader, path + "?cursor=" + cursor);
      assertThat(response.getStatusCode().value()).isEqualTo(400);
      assertThat(response.getBody().path("error").asString()).isEqualTo("invalid_card");
    }
  }
}
