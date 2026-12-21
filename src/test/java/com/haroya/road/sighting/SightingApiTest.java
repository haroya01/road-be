package com.haroya.road.sighting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.sighting.api.SightingCounts;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class SightingApiTest {
  private static final String TYPE = "しなの鉄道/SR1系";
  private static final String OTHER = "しなの鉄道/115系";
  private static final Instant NOW = Instant.parse("2026-12-22T14:59:59Z");
  @MockitoSpyBean SightingPhotoStore photos;
  @Autowired SightingCounts counts;
  @Autowired JdbcTemplate jdbc;
  @Autowired QueryContracts contracts;
  @Autowired TestClock clock;
  private final List<UUID> authors = new ArrayList<>();
  private DeviceFixture devices;
  private RestClient client;
  private String token;
  private byte[] jpeg;

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(NOW);
    devices = new DeviceFixture(jdbc);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    token = register("train");
    jpeg = jpeg(24, 16);
  }

  private String register(String nickname) throws Exception {
    String bearer =
        client
            .post()
            .uri("/api/devices")
            .body(Map.of("nickname", nickname))
            .retrieve()
            .body(JsonNode.class)
            .get("token")
            .asString();
    var hash = MessageDigest.getInstance("SHA-256").digest(bearer.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    authors.add(devices.idFor(hash));
    return bearer;
  }

  @AfterEach
  void cleanup() {
    for (UUID id : authors) {
      jdbc.update(
          "DELETE FROM sighting_photos WHERE sighting IN (SELECT id FROM sightings WHERE device_id=UUID_TO_BIN(?))",
          id.toString());
      jdbc.update("DELETE FROM sightings WHERE device_id=UUID_TO_BIN(?)", id.toString());
    }
    devices.close();
  }

  @Test
  void approvesImmediatelyAndListsOnlyOwnNewestFirst() throws Exception {
    assertThat(
            ok(contracts.capture("sighting-list-empty", () -> list(token)).value(), 200).isEmpty())
        .isTrue();
    JsonNode first =
        ok(
            contracts.capture("sighting-submit-first", () -> send(token, TYPE, jpeg, null)).value(),
            201);
    assertThat(first.get("id").isString()).isTrue();
    assertThat(first.get("typeId").asString()).isEqualTo(TYPE);
    assertThat(first.get("status").asString()).isEqualTo("approved");
    assertThat(first.path("takenAt").isNull() || !first.has("takenAt")).isTrue();
    assertThat(first.get("submittedAt").asString()).isEqualTo(NOW.toString());
    assertThat(first.get("decidedAt")).isEqualTo(first.get("submittedAt"));
    clock.set(NOW.plusSeconds(1));
    var next = ok(send(token, OTHER, jpeg, "2026-12-22T23:59:59+09:00"), 201);
    assertThat(next.get("takenAt").asString()).isEqualTo(NOW.toString());
    ok(send(register("other"), TYPE, jpeg, null), 201);
    assertThat(ok(contracts.capture("sighting-list-mine", () -> list(token)).value(), 200).values())
        .containsExactly(next, first);
  }

  @Test
  void requiresAuthentication() throws Exception {
    error(
        contracts.capture("sighting-submit-anonymous", () -> send("", TYPE, jpeg, null)).value(),
        401,
        "unauthorized");
    error(
        contracts.capture("sighting-list-anonymous", () -> list("")).value(), 401, "unauthorized");
    error(list(UUID.randomUUID().toString()), 401, "unauthorized");
  }

  @Test
  void keepsOriginalOnResubmissionEvenOnAnotherDay() {
    var original = ok(send(token, TYPE, jpeg, NOW.toString()), 201);
    clock.set(NOW.plusSeconds(1));
    error(send(token, TYPE, jpeg, null), 409, "already_submitted");
    assertThat(ok(list(token), 200).values()).containsExactly(original);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "unknown", "しなの鉄道/unknown", "しなの鉄道/SR1系 "})
  void rejectsUnknownType(String type) throws Exception {
    error(
        contracts.capture("sighting-submit-invalid", () -> send(token, type, jpeg, null)).value(),
        400,
        "type_id");
    assertThat(ok(list(token), 200).isEmpty()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"bad", "2026-12-22T15:00:00Z", "0001-01-01T12:00:00Z"})
  void rejectsInvalidOrFutureTime(String taken) {
    error(send(token, TYPE, jpeg, taken), 400, "taken_at");
    assertThat(ok(list(token), 200).isEmpty()).isTrue();
  }

  @Test
  void rejectsEmptyNonJpegAndTruncatedPhoto() {
    for (byte[] invalid :
        List.of(new byte[0], new byte[] {1, 2}, Arrays.copyOf(jpeg, jpeg.length - 10))) {
      error(send(token, TYPE, invalid, null), 400, "photo");
    }
    assertThat(ok(list(token), 200).isEmpty()).isTrue();
  }

  @Test
  void enforcesByteAndEdgeLimits() throws Exception {
    error(
        contracts
            .capture(
                "sighting-submit-oversize",
                () -> send(token, TYPE, Arrays.copyOf(jpeg, 1_500_001), null))
            .value(),
        413,
        "too_large");
    error(send(token, TYPE, jpeg(2049, 1), null), 413, "too_large");
    error(send(token, TYPE, jpeg(1, 2049), null), 413, "too_large");
    ok(send(token, TYPE, Arrays.copyOf(jpeg(2048, 2048), 1_500_000), null), 201);
  }

  @Test
  void reencodesBothSizesWithoutExifAndPreservesAspectRatio() throws Exception {
    var source = jpeg(600, 1200);
    var out = new ByteArrayOutputStream();
    out.write(source, 0, 2);
    out.write(
        HexFormat.of()
            .parseHex("ffe1002245786966000049492a0008000000010012010300010000000100000000000000"));
    out.write(source, 2, source.length - 2);
    var made = ok(send(token, TYPE, out.toByteArray(), null), 201);
    long id = Long.parseLong(made.get("id").asString());
    var row = jdbc.queryForMap("SELECT jpeg, thumbnail FROM sighting_photos WHERE sighting=?", id);
    checkImage((byte[]) row.get("jpeg"), 600, 1200);
    checkImage((byte[]) row.get("thumbnail"), 240, 480);
  }

  private static void checkImage(byte[] bytes, int width, int height) throws Exception {
    assertThat(new String(bytes, StandardCharsets.ISO_8859_1)).doesNotContain("Exif");
    assertThat(bytes.length).isLessThanOrEqualTo(1_500_000);
    var image = ImageIO.read(new ByteArrayInputStream(bytes));
    assertThat(image.getWidth()).isEqualTo(width);
    assertThat(image.getHeight()).isEqualTo(height);
  }

  @Test
  void concurrentSubmissionsOfSameTypeCommitOnlyOnce() throws Exception {
    assertThat(race(TYPE, TYPE)).containsExactlyInAnyOrder(201, 409);
    assertThat(ok(list(token), 200).size()).isOne();
  }

  @Test
  void dailyLimitIsAtomicAndResetsAtTokyoMidnight() throws Exception {
    var types = Files.readAllLines(Path.of("src/main/resources/sighting-types.txt"));
    assertThat(types).hasSize(988).doesNotHaveDuplicates();
    ok(send(token, types.getFirst(), jpeg, null), 201);
    for (String type : types.subList(1, 29))
      ok(
          contracts.capture("sighting-submit-next", () -> send(token, type, jpeg, null)).value(),
          201);
    error(
        contracts
            .capture("sighting-submit-duplicate", () -> send(token, types.getFirst(), jpeg, null))
            .value(),
        409,
        "already_submitted");
    assertThat(race(types.get(29), types.get(30))).containsExactlyInAnyOrder(201, 429);
    error(
        contracts
            .capture("sighting-submit-limit", () -> send(token, types.get(31), jpeg, null))
            .value(),
        429,
        "daily_limit");
    assertThat(ok(list(token), 200).size()).isEqualTo(30);
    ok(send(register("second"), types.get(31), jpeg, null), 201);
    clock.set(NOW.plusSeconds(1));
    ok(send(token, types.get(31), jpeg, null), 201);
    assertThat(ok(list(token), 200).size()).isEqualTo(31);
  }

  @Test
  void simultaneousDifferentFirstSubmissionsBothSucceed() throws Exception {
    assertThat(race(TYPE, OTHER)).containsExactly(201, 201);
    assertThat(ok(list(token), 200).size()).isEqualTo(2);
  }

  @Test
  void failureAfterBothImagesRollsBackSubmissionAndCount() throws Exception {
    doAnswer(
            call -> {
              call.callRealMethod();
              throw ApiException.conflict("storage");
            })
        .doCallRealMethod()
        .when(photos)
        .save(anyLong(), any());
    error(send(token, TYPE, jpeg, null), 409, "storage");
    assertThat(ok(list(token), 200).isEmpty()).isTrue();
    assertThat(counts.approvedBy(authors.getFirst())).isZero();
    ok(send(token, TYPE, jpeg, null), 201);
    assertThat(
            contracts
                .capture("sighting-count-approved", () -> counts.approvedBy(authors.getFirst()))
                .value())
        .isOne();
  }

  private List<Integer> race(String a, String b) throws Exception {
    var gate = new CyclicBarrier(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var results =
          List.of(a, b).stream()
              .map(
                  type ->
                      pool.submit(
                          () -> {
                            gate.await(10, TimeUnit.SECONDS);
                            return send(token, type, jpeg, null).getStatusCode().value();
                          }))
              .toList();
      return List.of(
          results.getFirst().get(20, TimeUnit.SECONDS),
          results.getLast().get(20, TimeUnit.SECONDS));
    }
  }

  private static byte[] jpeg(int width, int height) throws Exception {
    var out = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "jpeg", out);
    return out.toByteArray();
  }

  private ResponseEntity<JsonNode> send(String bearer, String type, byte[] photo, String taken) {
    var parts = new LinkedMultiValueMap<String, Object>();
    parts.add("typeId", type);
    if (taken != null) parts.add("takenAt", taken);
    parts.add(
        "photo",
        new ByteArrayResource(photo) {
          @Override
          public String getFilename() {
            return "photo.jpg";
          }
        });
    var call = client.post().uri("/api/sightings").contentType(MediaType.MULTIPART_FORM_DATA);
    if (!bearer.isEmpty()) call.headers(h -> h.setBearerAuth(bearer));
    return call.body(parts).retrieve().toEntity(JsonNode.class);
  }

  private ResponseEntity<JsonNode> list(String bearer) {
    var call = client.get().uri("/api/me/sightings");
    if (!bearer.isEmpty()) call.headers(h -> h.setBearerAuth(bearer));
    return call.retrieve().toEntity(JsonNode.class);
  }

  private static JsonNode ok(ResponseEntity<JsonNode> response, int code) {
    assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(code);
    return response.getBody();
  }

  private static void error(ResponseEntity<JsonNode> response, int code, String error) {
    assertThat(ok(response, code).path("error").asString()).isEqualTo(error);
  }
}
