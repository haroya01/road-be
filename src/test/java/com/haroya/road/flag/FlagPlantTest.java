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
        {"id":%d,"station":"miyajima-pier","title":"海","content":{"body":"波\\n\\n風","nickname":"writer","hasPhoto":false},"openings":[]}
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
    assertThat(created(submit()).get("id")).isNotEqualTo(first.get("id"));
    assertThat(count()).isEqualTo(2);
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
}
