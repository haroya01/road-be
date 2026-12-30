package com.haroya.road.flag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.storage.api.PhotoObjects;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import com.haroya.road.support.TestS3;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.client.RestClient;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@IntegrationTest
class FlagPlantTest {
  @Autowired TestS3 s3;
  @Autowired PhotoObjects objects;
  @Autowired S3FlagPhotoStore index;
  @Autowired JdbcTemplate jdbc;
  @Autowired JsonMapper json;
  @Autowired QueryContracts contracts;
  @MockitoSpyBean FlagRepository flags;
  @MockitoSpyBean FlagPhotoStore photos;
  private final List<String> authors = new ArrayList<>();
  private DeviceFixture devices;
  private RestClient client;
  private String token;
  private ObjectNode post;
  private ObjectNode alight;

  @BeforeEach
  void setup(@LocalServerPort int port, @Autowired TestClock clock) throws Exception {
    clock.set(Instant.ofEpochMilli(10000));
    devices = new DeviceFixture(jdbc);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    token = register("writer");
    post =
        json.createObjectNode()
            .put("requestId", UUID.randomUUID().toString())
            .put("title", "  海  ")
            .put("body", " 波\n\n\n風 ");
    alight =
        post.putObject("alight")
            .put("station", "miyajima-pier")
            .put("line", "jr-miyajima")
            .put("time", 1)
            .put("verified", true)
            .put("ride", UUID.randomUUID().toString());
  }

  private String register(String nickname) throws Exception {
    var response = DeviceFixture.issue(jdbc, nickname);
    String bearer = response.get("token").asString();
    var hash = MessageDigest.getInstance("SHA-256").digest(bearer.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    authors.add(devices.idFor(hash).toString());
    return bearer;
  }

  @AfterEach
  void cleanup() {
    for (String id : authors) {
      jdbc.update(
          "DELETE FROM flag_photos WHERE flag IN (SELECT id FROM people_flags WHERE author=UUID_TO_BIN(?))",
          id);
      jdbc.update("DELETE FROM people_flags WHERE author=UUID_TO_BIN(?)", id);
    }
    devices.close();
  }

  @Test
  void plantsAtClaimedStationWithEmptyOpenings() throws Exception {
    post.put("station", "s005093").putNull("photo");
    var result = created(contracts.capture("flag-plant-text", this::submit).value());
    long id = result.get("id").asLong();
    assertThat(id).isPositive();
    assertThat(result)
        .isEqualTo(
            json.readTree(
                """
        {"id":%d,"station":"miyajima-pier","title":"海","content":{"body":"波\\n\\n風","nickname":"writer","hasPhoto":false,"stamped":true},"openings":[]}
        """
                    .formatted(id)));
    assertThat(
            jdbc.queryForObject(
                "SELECT station FROM people_flags WHERE id=? AND author=UUID_TO_BIN(?)",
                String.class,
                id,
                authors.getFirst()))
        .isEqualTo("miyajima-pier");
    assertThat(jdbc.queryForList("SELECT flag FROM flag_photos WHERE flag=?", id)).isEmpty();
  }

  @Test
  void rejectsUnauthenticatedAndUnverifiedClaims() throws Exception {
    error(
        contracts.capture("flag-plant-anonymous", () -> send("", post)).value(),
        401,
        "unauthorized");
    error(send(UUID.randomUUID().toString(), post), 401, "unauthorized");
    var valid = alight.deepCopy();
    for (var invalid :
        List.of(
            valid.deepCopy().put("station", "unknown"),
            valid.deepCopy().putNull("station"),
            valid.deepCopy().put("line", 123),
            valid.deepCopy().putNull("ride"),
            valid.deepCopy().put("line", "1e5c54c3fe"),
            valid.deepCopy().put("verified", false),
            valid.deepCopy().put("verified", 1),
            valid.deepCopy().put("ride", "1-1-1-1-1"),
            valid.deepCopy().put("time", 0),
            valid.deepCopy().put("time", 70001),
            valid.deepCopy().put("time", 1.1))) {
      post.set("alight", invalid);
      error(contracts.capture("flag-plant-invalid", this::submit).value(), 403, "alight");
    }
    post.remove("alight");
    error(contracts.capture("flag-plant-invalid", this::submit).value(), 403, "alight");
    assertThat(count()).isZero();
  }

  @Test
  void rejectsBlankMissingAndMultilineTitlesAndRequiresBody() {
    for (String invalid : List.of(" ", "海\n", "波\u2028風", "a\rb")) {
      post.put("title", invalid);
      error(submit(), 400, "text");
    }
    post.remove("title");
    error(submit(), 400, "text");
    post.put("title", "海");
    for (String invalid : List.of("", "\n")) {
      post.put("body", invalid);
      error(submit(), 400, "text");
    }
    post.remove("body");
    error(submit(), 400, "text");
    assertThat(count()).isZero();
  }

  @Test
  void rejectsBannedWordsInTitleAndBody() {
    post.put("title", "死ね");
    error(submit(), 400, "banned_words");
    post.put("title", "海").put("body", "死ね");
    error(submit(), 400, "banned_words");
    assertThat(count()).isZero();
  }

  @ParameterizedTest
  @ValueSource(strings = {"👩‍👩‍👧‍👧", "🇯🇵", "🚃", "👩🏾‍❤️‍💋‍👨🏿"})
  void countsGraphemesAndPersistsBothLimits(String grapheme) {
    String title = grapheme.repeat(60);
    String body = grapheme.repeat(280);
    post.put("title", title + grapheme);
    error(submit(), 400, "text");
    post.put("title", "海").put("body", body + grapheme);
    error(submit(), 400, "text");
    assertThat(count()).isZero();

    post.put("title", title).put("body", body);
    alight.put("time", 70000);
    var flag = created(submit());
    assertThat(flag.path("title").asString()).isEqualTo(title);
    assertThat(flag.path("content").path("body").asString()).isEqualTo(body);
    assertThat(created(submit())).isEqualTo(flag);
  }

  @Test
  void normalizesCombiningMarksBeforeCheckingLength() {
    post.put("title", "e\u0301".repeat(60));
    assertThat(created(submit()).path("title").asString()).isEqualTo("é".repeat(60));
  }

  @Test
  void requiresCanonicalRequestId() {
    post.remove("requestId");
    error(submit(), 400, "request_id");
    post.put("requestId", "invalid");
    error(submit(), 400, "request_id");
    post.put("requestId", "1-1-1-1-1");
    error(submit(), 400, "request_id");
    assertThat(count()).isZero();
  }

  @Test
  void jsonLimitAllowsMaxPhotoAndFullyEscapedTextAndCountsTrailingWhitespace() throws Exception {
    String grapheme = "\\uD83D\\uDE83" + "\\uDB40\\uDD00".repeat(9);
    byte[] photo = Arrays.copyOf(jpeg(24, 16), 1_500_000);
    post.put("photo", Base64.getEncoder().encodeToString(photo))
        .put("title", "TITLE")
        .put("body", "BODY");
    String jsonBody =
        post.toString()
            .replace("\"TITLE\"", "\"" + grapheme.repeat(60) + "\"")
            .replace("\"BODY\"", "\"" + grapheme.repeat(280) + "\"");
    String padded =
        jsonBody + " ".repeat(2_044_896 - jsonBody.getBytes(StandardCharsets.UTF_8).length);
    error(send(token, padded + " "), 413, "too_large");
    assertThat(count()).isZero();
    created(send(token, padded));
    assertThat(count()).isOne();
  }

  @Test
  void retryDoesNotReturnGloballyHiddenContent() throws Exception {
    long id = created(submit()).get("id").asLong();
    jdbc.update("update people_flags set moderation_hidden=true where id=?", id);
    error(contracts.capture("flag-plant-retry", this::submit).value(), 404, "not_found");
    assertThat(count()).isOne();
  }

  @Test
  void retriesAreScopedToAuthorAndPostingIntent() throws Exception {
    var first = created(submit());
    assertThat(created(contracts.capture("flag-plant-retry", this::submit).value()))
        .isEqualTo(first);
    assertThat(created(send(register("second"), post)).get("id")).isNotEqualTo(first.get("id"));
    post.put("body", "別");
    error(submit(), 409, "request_id");
    post.put("body", "波\n\n風").put("requestId", UUID.randomUUID().toString());
    error(submit(), 409, "notebook_day");
    assertThat(count()).isOne();
  }

  @Test
  void rotatesAndReencodesJpegAtByteLimitWithoutExif() throws Exception {
    var jpeg = jpeg(24, 16);
    var bytes = new ByteArrayOutputStream();
    bytes.write(jpeg, 0, 2);
    bytes.write(
        HexFormat.of()
            .parseHex("ffe1002245786966000049492a0008000000010012010300010000000600000000000000"));
    bytes.write(jpeg, 2, jpeg.length - 2);
    var original = Arrays.copyOf(bytes.toByteArray(), 1_500_000);
    post.put("photo", Base64.getEncoder().encodeToString(original));
    var flag = created(contracts.capture("flag-plant-photo", this::submit).value());
    assertThat(flag.path("content").path("hasPhoto").asBoolean()).isTrue();
    String key =
        jdbc.queryForObject(
            "SELECT object_key FROM flag_photos WHERE flag=?",
            String.class,
            flag.get("id").asLong());
    assertThat(key).startsWith("flags/" + flag.get("id").asLong() + "/");
    assertThat(index.referenced(List.of(key, "absent"))).containsExactly(key);
    byte[] stored = objects.get(key).orElseThrow();
    assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("Exif");
    var image = ImageIO.read(new ByteArrayInputStream(stored));
    assertThat(image.getWidth()).isEqualTo(16);
    assertThat(image.getHeight()).isEqualTo(24);
    assertThat(created(submit())).isEqualTo(flag);
    post.put("photo", Base64.getEncoder().encodeToString(jpeg));
    error(submit(), 409, "request_id");
    assertThat(count()).isOne();
  }

  @Test
  void rejectsOneByteOverPhotoLimitBeforeSaving() throws Exception {
    byte[] photo = Arrays.copyOf(jpeg(24, 16), 1_500_001);
    post.put("photo", Base64.getEncoder().encodeToString(photo));
    error(submit(), 413, "too_large");
    assertThat(count()).isZero();
  }

  @Test
  void checksPixelCountAtTheLimitAndOnePixelOver() throws Exception {
    post.put("photo", Base64.getEncoder().encodeToString(jpeg(2113, 1985)));
    error(submit(), 413, "too_large");
    assertThat(count()).isZero();
    post.put("photo", Base64.getEncoder().encodeToString(jpeg(2048, 2048)));
    created(submit());
  }

  @Test
  void rejectsBrokenJsonBase64AndNonJpegData() {
    for (String invalid :
        List.of("", "null", "[]", "{", "{\"alight\":null," + post.toString().substring(1))) {
      error(send(token, invalid), 400, "body_unreadable");
    }
    error(send(token, post.toString() + " {}"), 400, "body_unreadable");
    for (String invalid : List.of("", "%%%", "YWJj", "/9j/")) {
      post.put("photo", invalid);
      error(submit(), 400, "photo");
    }
    post.put("photo", 42);
    error(submit(), 400, "photo");
    assertThat(count()).isZero();
  }

  @Test
  void concurrentRetriesCommitOnePhotoAndOneFlag() throws Exception {
    post.put("photo", Base64.getEncoder().encodeToString(jpeg(24, 16)));
    var barrier = new CyclicBarrier(2);
    doAnswer(
            call -> {
              barrier.await(10, TimeUnit.SECONDS);
              return call.callRealMethod();
            })
        .when(flags)
        .insert(any(), any());
    try (var workers = Executors.newFixedThreadPool(2)) {
      var first = workers.submit(this::submit);
      var second = workers.submit(this::submit);
      var result = created(first.get(20, TimeUnit.SECONDS));
      assertThat(created(second.get(20, TimeUnit.SECONDS))).isEqualTo(result);
      assertThat(count()).isOne();
      verify(photos).save(anyLong(), any());
      assertThat(
              jdbc.queryForList(
                  "SELECT flag FROM flag_photos WHERE flag=?",
                  Long.class,
                  result.get("id").asLong()))
          .hasSize(1);
    }
  }

  @Test
  void uploadOutageRollsBack() throws Exception {
    post.put("photo", Base64.getEncoder().encodeToString(jpeg(24, 16)));
    s3.failNext(PutObjectRequest.class);
    error(submit(), 503, "photo_storage_unavailable");
    assertThat(count()).isZero();
  }

  @Test
  void failureAfterWritingPhotoRollsBackAndReleasesRequestId() throws Exception {
    post.put("photo", Base64.getEncoder().encodeToString(jpeg(24, 16)));
    var failed = new AtomicLong();
    doAnswer(
            call -> {
              call.callRealMethod();
              failed.set(call.getArgument(0, Long.class));
              throw ApiException.conflict("storage");
            })
        .doCallRealMethod()
        .when(photos)
        .save(anyLong(), any());
    error(submit(), 409, "storage");
    assertThat(s3.keys("flags/" + failed.get() + "/")).hasSize(1);
    int before = s3.reads();
    var missing =
        client
            .get()
            .uri("/api/flags/{id}/photo", failed.get())
            .headers(h -> h.setBearerAuth(token))
            .retrieve()
            .toEntity(JsonNode.class);
    error(missing, 404, "not_found");
    assertThat(s3.reads()).isEqualTo(before);
    assertThat(count()).isZero();
    created(submit());
    assertThat(count()).isOne();
  }

  private static byte[] jpeg(int width, int height) throws Exception {
    var out = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "jpeg", out);
    return out.toByteArray();
  }

  private int count() {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM people_flags WHERE author=UUID_TO_BIN(?)",
        Integer.class,
        authors.getFirst());
  }

  private ResponseEntity<JsonNode> submit() {
    return send(token, post);
  }

  private ResponseEntity<JsonNode> send(String bearer, Object request) {
    var call = client.post().uri("/api/flags").contentType(MediaType.APPLICATION_JSON);
    if (!bearer.isEmpty()) call.headers(h -> h.setBearerAuth(bearer));
    return call.body(request).retrieve().toEntity(JsonNode.class);
  }

  private static JsonNode created(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(201);
    return response.getBody();
  }

  private static void error(ResponseEntity<JsonNode> response, int code, String error) {
    assertThat(response.getStatusCode().value()).isEqualTo(code);
    assertThat(response.getBody().path("error").asString()).isEqualTo(error);
  }

  private ObjectNode note(String station) {
    var note =
        post.deepCopy().put("station", station).put("requestId", UUID.randomUUID().toString());
    note.remove("alight");
    return note;
  }

  private ResponseEntity<JsonNode> write(ObjectNode note) {
    return client
        .post()
        .uri("/api/flags/notebook")
        .headers(h -> h.setBearerAuth(token))
        .body(note)
        .retrieve()
        .toEntity(JsonNode.class);
  }

  private ResponseEntity<JsonNode> get(String path) {
    return client
        .get()
        .uri(path)
        .headers(h -> h.setBearerAuth(token))
        .retrieve()
        .toEntity(JsonNode.class);
  }

  private static final String HOME = "miyajima-pier";
  private static final String BOOK = "/api/stations/" + HOME + "/notebook";

  @Test
  void stationDayIsSharedAcrossBothRoutesAndDeletionReleasesIt(@Autowired TestClock clock)
      throws Exception {
    var midnight = Instant.parse("2026-12-30T15:00:00Z");
    clock.set(midnight.minusNanos(1));
    var page = note(HOME).put("at", midnight.toEpochMilli());
    var saved = created(write(page));
    assertThat(saved.at("/content/stamped").isBoolean()).isTrue();
    assertThat(saved.at("/content/stamped").asBoolean()).isFalse();
    assertThat(saved.at("/content/body").asString()).isEqualTo("波\n\n風");
    assertThat(created(write(page))).isEqualTo(saved);
    error(write(page.deepCopy().put("at", midnight.toEpochMilli() - 1)), 409, "request_id");
    error(contracts.capture("flag-notebook-day", this::submit).value(), 409, "notebook_day");
    error(write(note(HOME)), 409, "notebook_day");
    created(write(note("s005093")));
    clock.set(midnight);
    var train = created(submit());
    error(write(note(HOME)), 409, "notebook_day");
    assertThat(
            client
                .delete()
                .uri("/api/flags/{id}", train.get("id").asLong())
                .headers(h -> h.setBearerAuth(token))
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(204);
    var fresh = created(write(note(HOME)));
    assertThat(
            client
                .delete()
                .uri("/api/flags/{id}", fresh.get("id").asLong())
                .headers(h -> h.setBearerAuth(token))
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(204);
    created(write(note(HOME)));
  }

  @Test
  void checksStationTextAndPhotoBeforeWriting() {
    error(write(note("unknown")), 404, "not_found");
    error(get("/api/stations/unknown/notebook"), 404, "not_found");
    error(write(note(HOME).put("body", "死ね")), 400, "banned_words");
    error(write(note(HOME).put("title", "a\nb")), 400, "text");
    error(write(note(HOME).put("photo", "abc")), 400, "photo");
    assertThat(count()).isZero();
  }

  @Test
  void checksSkyAndTimeAndReturnsThemForBothRoutes() throws Exception {
    var sky =
        json.createObjectNode()
            .put("label", "大雪 -1℃")
            .put("effect", "snow")
            .put("night", true)
            .put("intensity", "heavy")
            .put("credit", "apple");
    var page = note(HOME);
    for (String key : List.of("effect", "intensity", "credit", "night")) {
      page.set("sky", sky.deepCopy().put(key, "unknown"));
      error(contracts.capture("flag-plant-invalid", () -> write(page)).value(), 400, "sky");
    }
    for (String key : List.of("effect", "credit", "night", "label")) {
      var partial = sky.deepCopy();
      partial.remove(key);
      page.set("sky", partial);
      error(write(page), 400, "sky");
    }
    var objectCredit = sky.deepCopy();
    objectCredit.putObject("credit");
    page.set("sky", objectCredit);
    error(write(page), 400, "sky");
    for (String label : List.of("", "曇\n", "天".repeat(17))) {
      page.set("sky", sky.deepCopy().put("label", label));
      error(contracts.capture("flag-plant-invalid", () -> write(page)).value(), 400, "sky");
    }
    page.set("sky", sky.deepCopy().put("label", "死ね"));
    error(write(page), 400, "banned_words");
    page.set("sky", sky);
    for (long at : List.of(10000L - 86400001, 10000L + 86400001, Long.MIN_VALUE, Long.MAX_VALUE))
      error(write(page.put("at", at)), 400, "at");
    error(
        contracts.capture("flag-plant-invalid", () -> write(page.put("at", 1.5))).value(),
        400,
        "at");
    error(send(token, post.deepCopy().put("at", "1")), 400, "at");
    var saved = created(write(page.put("at", 10000L - 86400000)));
    assertThat(saved.at("/content/sky")).isEqualTo(sky);
    assertThat(saved.at("/content/at").asLong()).isEqualTo(10000L - 86400000);
    assertThat(created(write(page))).isEqualTo(saved);
    page.set("sky", sky.deepCopy().put("night", false));
    error(write(page), 409, "request_id");
    alight.put("station", "s005093").put("line", "1e5c54c3fe");
    sky.remove("intensity");
    sky.put("effect", "clear").put("label", "天".repeat(16));
    post.set("sky", sky);
    post.put("at", 10000L + 86400000);
    created(submit());
    var content = get("/api/stations/s005093/notebook").getBody().at("/cards/0/content");
    assertThat(content.path("stamped").asBoolean()).isTrue();
    assertThat(content.at("/sky/label")).isEqualTo(sky.get("label"));
    assertThat(content.path("at").asLong()).isEqualTo(10000L + 86400000);
  }

  @Test
  void stationPageAndNationalSummaryHaveFixedQueriesAndViewerSpecificCounts() throws Exception {
    var train = created(submit());
    var other = register("another");
    var newer = created(send(other, post));
    created(write(note("s005093")));
    var page =
        contracts.capture("flag-notebook-page", () -> get(BOOK + "?limit=1")).value().getBody();
    assertThat(page.path("total").asInt()).isEqualTo(2);
    assertThat(page.path("cards").size()).isOne();
    assertThat(page.at("/cards/0/id")).isEqualTo(newer.get("id"));
    assertThat(page.at("/cards/0/mine").asBoolean(true)).isFalse();
    assertThat(page.at("/cards/0/content/nickname").asString()).isEqualTo("another");
    var next = get(BOOK + "?before=" + newer.get("id").asLong()).getBody();
    assertThat(next.path("total").asInt()).isEqualTo(2);
    assertThat(next.at("/cards/0/id")).isEqualTo(train.get("id"));
    assertThat(next.at("/cards/0/mine").asBoolean()).isTrue();
    assertThat(next.at("/cards/0/content/stamped").asBoolean()).isTrue();
    var end = get(BOOK + "?before=" + train.get("id").asLong()).getBody();
    assertThat(end.path("total").asInt()).isEqualTo(2);
    assertThat(end.path("cards").size()).isZero();
    var summary =
        contracts.capture("flag-notebooks", () -> get("/api/notebooks")).value().getBody();
    assertThat(summary)
        .isEqualTo(
            json.readTree(
                """
      [{"station":"miyajima-pier","count":2,"newest":0},{"station":"s005093","count":1,"newest":0}]
      """));
  }

  @Test
  void oneConcurrentRequestWinsPerStationAndAtTheDailyCap() throws Exception {
    race(HOME, HOME, 409);
    var stations = Station.load().keySet().stream().filter(s -> !s.equals(HOME)).limit(21).toList();
    for (String station : stations.subList(0, 18)) created(write(note(station)));
    race(stations.get(18), stations.get(19), 429);
    error(write(note(HOME)), 409, "notebook_day");
    error(
        contracts.capture("flag-notebook-day", () -> write(note(stations.get(20)))).value(),
        429,
        "daily_limit");
    assertThat(count()).isEqualTo(20);
    contracts.capture("flag-notebooks", () -> get("/api/notebooks"));
  }

  private void race(String a, String b, int loser) throws Exception {
    var gate = new CyclicBarrier(2);
    try (var workers = Executors.newFixedThreadPool(2)) {
      var results =
          List.of(a, b).stream()
              .map(
                  station ->
                      workers.submit(
                          () -> {
                            var request = note(station);
                            gate.await(10, TimeUnit.SECONDS);
                            return write(request).getStatusCode().value();
                          }))
              .toList();
      assertThat(
              List.of(
                  results.getFirst().get(20, TimeUnit.SECONDS),
                  results.getLast().get(20, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(201, loser);
    }
  }

  @Test
  void boundsNotebookPagesAndReadsOldRowsAsStamped() {
    jdbc.update(
        """
      insert into people_flags(author,request_hash,station,title,body,created_at)
      with recursive n(i) as (select 1 union all select i+1 from n where i<51)
      select uuid_to_bin(?),random_bytes(32),?,'title','body','1970-01-01 15:00:00' from n
      """,
        authors.getFirst(),
        HOME);
    var first = get(BOOK).getBody();
    assertThat(first.path("cards").size()).isEqualTo(30);
    assertThat(first.at("/cards/0/content/stamped").asBoolean()).isTrue();
    assertThat(first.at("/cards/0/content").has("sky")).isFalse();
    assertThat(first.path("total").asInt()).isEqualTo(51);
    assertThat(get(BOOK + "?limit=51").getBody().path("cards").size()).isEqualTo(50);
    error(get(BOOK + "?limit=0"), 400, "notebook_page");
    error(get(BOOK + "?before=-1"), 400, "notebook_page");
    assertThat(get("/api/notebooks").getBody().at("/0/newest").asLong()).isEqualTo(1);
  }

  @Test
  void allNotebookRoutesRequireADevice() {
    for (String path : List.of(BOOK, "/api/notebooks")) {
      error(client.get().uri(path).retrieve().toEntity(JsonNode.class), 401, "unauthorized");
    }
    error(
        client
            .post()
            .uri("/api/flags/notebook")
            .body(note(HOME))
            .retrieve()
            .toEntity(JsonNode.class),
        401,
        "unauthorized");
  }

  @Test
  void retryIdentityIncludesTheStampAndPrecedesTheDayLimit() throws Exception {
    var page = note(HOME).put("requestId", post.get("requestId").asString());
    var first = created(contracts.capture("flag-plant-text", () -> write(page)).value());
    error(submit(), 409, "request_id");
    assertThat(created(contracts.capture("flag-plant-retry", () -> write(page)).value()))
        .isEqualTo(first);
  }
}
