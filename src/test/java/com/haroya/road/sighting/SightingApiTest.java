package com.haroya.road.sighting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.api.ProfileReview;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.record.api.PublicRecords;
import com.haroya.road.sighting.api.SightingCounts;
import com.haroya.road.storage.api.PhotoObjects;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import com.haroya.road.support.TestS3;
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
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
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
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class SightingApiTest {
  @Autowired TestS3 s3;
  @Autowired PhotoObjects objects;
  @Autowired S3SightingPhotoStore index;
  private static final String TYPE = "しなの鉄道/SR1系";
  private static final String OTHER = "しなの鉄道/115系";
  private static final Instant NOW = Instant.parse("2026-12-22T14:59:59Z");
  @MockitoSpyBean SightingPhotoStore photos;
  @MockitoSpyBean PublicRecords records;
  @Autowired SightingCounts counts;
  @Autowired ProfileReview review;
  @Autowired TransactionTemplate tx;
  @Autowired JdbcTemplate jdbc;
  @Autowired QueryContracts contracts;
  @Autowired TestClock clock;
  private final List<UUID> authors = new ArrayList<>();
  private final Map<String, String> marks = new HashMap<>();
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
    var registered = DeviceFixture.issue(jdbc, nickname);
    String bearer = registered.get("token").asString();
    marks.put(bearer, registered.get("mark").asString());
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
  void visitorListRequiresAuthenticationAndAnExactMark() throws Exception {
    error(measuredList("anonymous", "", marks.get(token)), 401, "unauthorized");
    error(
        measuredList("unknown", UUID.randomUUID().toString(), marks.get(token)),
        401,
        "unauthorized");
    error(measuredList("missing", token, marks.get(token) + "x"), 404, "not_found");
  }

  @Test
  void visitorListDistinguishesPrivateFromPublicEmptyAndMatchesProfileCount() throws Exception {
    var viewer = register("viewer");
    var mark = marks.get(token);
    error(measuredList("private", viewer, mark), 404, "not_found");
    publish();
    try {
      var empty = ok(measuredList("public", viewer, mark), 200);
      assertThat(empty.isArray()).isTrue();
      assertThat(empty.size()).isZero();
      assertThat(counts.approvedBy(authors.getFirst())).isZero();
      var first = ok(send(token, TYPE, jpeg, NOW.toString()), 201);
      ok(send(viewer, TYPE, jpeg, null), 201);
      var next = ok(send(token, OTHER, jpeg, null), 201);
      var items = ok(measuredList("public", viewer, mark), 200);
      assertThat(items.isArray()).isTrue();
      assertThat(items.size()).isEqualTo(2);
      assertThat(counts.approvedBy(authors.getFirst())).isEqualTo(items.size());
      assertPublicItem(items.get(0), next);
      assertPublicItem(items.get(1), first);
    } finally {
      withdraw();
    }
    error(measuredList("private", viewer, mark), 404, "not_found");
    var own = ok(measuredList("owner", token, mark), 200);
    assertThat(own.size()).isEqualTo(2);
    assertThat(own.get(1).has("takenAt")).isFalse();
  }

  private static void assertPublicItem(JsonNode actual, JsonNode submitted) {
    assertThat(actual.propertyNames()).containsExactlyInAnyOrder("id", "typeId");
    assertThat(actual.get("id")).isEqualTo(submitted.get("id"));
    assertThat(actual.get("typeId")).isEqualTo(submitted.get("typeId"));
  }

  @Test
  void hiddenProfileLooksMissingToVisitorsUntilRestored() throws Exception {
    var viewer = register("viewer");
    var mark = marks.get(token);
    var item = ok(send(token, TYPE, jpeg(1200, 600), null), 201);
    publish();
    try {
      tx.executeWithoutResult(status -> review.setHidden(mark, true));
      error(measuredList("missing", viewer, mark), 404, "not_found");
      assertPublicItem(ok(measuredList("owner", token, mark), 200).get(0), item);
      long id = Long.parseLong(item.get("id").asString());
      for (String size : List.of("thumb", "full")) {
        notFound(photo(viewer, id, size));
        assertPhoto(photo(token, id, size), size);
      }
      tx.executeWithoutResult(status -> review.setHidden(mark, false));
      assertPhoto(photo(viewer, id, "full"), "full");
      assertPublicItem(ok(measuredList("public", viewer, mark), 200).get(0), item);
    } finally {
      withdraw();
    }
  }

  @Test
  void visitorCannotSeeASubmissionMadeAfterWithdrawalDuringRead() throws Exception {
    var viewer = register("viewer");
    publish();
    doAnswer(
            call -> {
              var summary = call.callRealMethod();
              withdraw();
              ok(send(token, TYPE, jpeg, NOW.toString()), 201);
              return summary;
            })
        .doCallRealMethod()
        .when(records)
        .summary(authors.getFirst());
    try {
      var items = ok(peopleList(viewer, marks.get(token)), 200);
      assertThat(items.isArray()).isTrue();
      assertThat(items.isEmpty()).isTrue();
      assertThat(counts.approvedBy(authors.getFirst())).isOne();
      error(peopleList(viewer, marks.get(token)), 404, "not_found");
    } finally {
      withdraw();
    }
  }

  private ResponseEntity<JsonNode> measuredList(String scenario, String bearer, String mark)
      throws Exception {
    int before = s3.reads();
    var response =
        contracts.capture("sighting-others-" + scenario, () -> peopleList(bearer, mark)).value();
    assertThat(s3.reads()).isEqualTo(before);
    return response;
  }

  private ResponseEntity<JsonNode> peopleList(String bearer, String mark) {
    var call = client.get().uri("/api/people/{mark}/sightings", mark);
    if (!bearer.isEmpty()) call.headers(h -> h.setBearerAuth(bearer));
    return call.retrieve().toEntity(JsonNode.class);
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
  @ValueSource(strings = {"bad", "2026-12-22T15:00:59.000000001Z", "0001-01-01T12:00:00Z"})
  void rejectsInvalidOrFutureTime(String taken) {
    error(send(token, TYPE, jpeg, taken), 400, "taken_at");
    assertThat(ok(list(token), 200).isEmpty()).isTrue();
  }

  @Test
  void clampsFastPhoneTimeBeforeSaving() {
    var item = ok(send(token, TYPE, jpeg, NOW.plusSeconds(60).toString()), 201);
    assertThat(item.get("takenAt").asString()).isEqualTo(NOW.toString());
    assertThat(ok(list(token), 200).get(0)).isEqualTo(item);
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
    var row =
        jdbc.queryForMap("SELECT full_key, thumb_key FROM sighting_photos WHERE sighting=?", id);
    var keys = s3.keys("sightings/" + id + "/");
    assertThat(keys).hasSize(2);
    assertThat(index.referenced(keys)).containsExactlyInAnyOrderElementsOf(keys);
    checkImage(objects.get((String) row.get("full_key")).orElseThrow(), 600, 1200);
    checkImage(objects.get((String) row.get("thumb_key")).orElseThrow(), 240, 480);
  }

  private static void checkImage(byte[] bytes, int width, int height) throws Exception {
    assertThat(new String(bytes, StandardCharsets.ISO_8859_1)).doesNotContain("Exif");
    assertThat(bytes.length).isLessThanOrEqualTo(1_500_000);
    var image = ImageIO.read(new ByteArrayInputStream(bytes));
    assertThat(image.getWidth()).isEqualTo(width);
    assertThat(image.getHeight()).isEqualTo(height);
  }

  @ParameterizedTest
  @ValueSource(strings = {"thumb", "full"})
  void rechecksRecordForEachDirectLinkButAlwaysAllowsOwner(String size) throws Exception {
    var viewer = register("viewer");
    long id = submitPhoto();
    var own = measuredPhoto("owner-" + size, token, id, size);
    assertPhoto(own, size);
    notFound(measuredPhoto("private", viewer, id, size));
    publish();
    try {
      var other = measuredPhoto(size, viewer, id, size);
      assertPhoto(other, size);
      assertThat(other.getBody()).isEqualTo(own.getBody());
    } finally {
      withdraw();
    }
    notFound(measuredPhoto("private", viewer, id, size));
    assertPhoto(photo(token, id, size), size);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void eitherBlockDirectionDeniesListAndBothSizesUntilUnblocked(boolean byOwner) throws Exception {
    var viewer = register("viewer");
    var third = register("third");
    long id = submitPhoto();
    publish();
    try {
      String blocker = byOwner ? token : viewer;
      String blocked = byOwner ? viewer : token;
      block(HttpMethod.PUT, blocker, blocked);
      try {
        error(measuredList("blocked", viewer, marks.get(token)), 404, "not_found");
        assertThat(ok(measuredList("public", third, marks.get(token)), 200).size()).isOne();
        notFound(measuredPhoto("blocked", viewer, id, "thumb"));
        notFound(measuredPhoto("blocked", viewer, id, "full"));
        assertPhoto(photo(third, id, "thumb"), "thumb");
      } finally {
        block(HttpMethod.DELETE, blocker, blocked);
      }
      assertThat(ok(measuredList("public", viewer, marks.get(token)), 200).size()).isOne();
      assertPhoto(photo(viewer, id, "full"), "full");
    } finally {
      withdraw();
    }
  }

  @Test
  void cannotCombinePublicRecordBeforeWithdrawalWithLaterUnblock() throws Exception {
    var viewer = register("viewer");
    long id = submitPhoto();
    publish();
    try {
      block(HttpMethod.PUT, token, viewer);
      doAnswer(
              call -> {
                var summary = call.callRealMethod();
                withdraw();
                block(HttpMethod.DELETE, token, viewer);
                return summary;
              })
          .when(records)
          .summary(authors.getFirst());
      notFound(photo(viewer, id, "full"));
      verify(records).summary(authors.getFirst());
    } finally {
      block(HttpMethod.DELETE, token, viewer);
      withdraw();
    }
  }

  @Test
  void missingSightingAndMissingPhotoReturnTheSameError() throws Exception {
    long id = submitPhoto();
    assertThat(jdbc.update("DELETE FROM sighting_photos WHERE sighting=?", id)).isOne();
    for (String size : List.of("thumb", "full")) {
      notFound(measuredPhoto("missing", token, 0, size));
      notFound(measuredPhoto("owner-" + size, token, id, size));
    }
  }

  @Test
  void requiresAuthenticationForPhoto() throws Exception {
    long id = submitPhoto();
    assertThat(measuredPhoto("anonymous", "", id, "thumb").getStatusCode().value()).isEqualTo(401);
    assertThat(
            measuredPhoto("unknown", UUID.randomUUID().toString(), id, "full")
                .getStatusCode()
                .value())
        .isEqualTo(401);
  }

  @Test
  void requiresAValidSize() throws Exception {
    long id = submitPhoto();
    for (String size : new String[] {null, "", "FULL", "small"}) {
      assertThat(measuredPhoto("invalid", token, id, size).getStatusCode().value()).isEqualTo(400);
    }
  }

  private long submitPhoto() throws Exception {
    return Long.parseLong(ok(send(token, TYPE, jpeg(1200, 600), null), 201).get("id").asString());
  }

  private ResponseEntity<byte[]> measuredPhoto(String scenario, String bearer, long id, String size)
      throws Exception {
    int before = s3.reads();
    var result =
        contracts.capture("sighting-photo-" + scenario, () -> photo(bearer, id, size)).value();
    assertThat(s3.reads() - before).isEqualTo(result.getStatusCode().is2xxSuccessful() ? 1 : 0);
    return result;
  }

  private ResponseEntity<byte[]> photo(String bearer, long id, String size) {
    String path = "/api/sightings/{id}/photo";
    var call = client.get().uri(size == null ? path : path + "?size={size}", id, size);
    if (!bearer.isEmpty()) call.headers(h -> h.setBearerAuth(bearer));
    return call.retrieve().toEntity(byte[].class);
  }

  private static void assertPhoto(ResponseEntity<byte[]> response, String size) throws Exception {
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    int width = size.equals("thumb") ? 480 : 1200;
    checkImage(response.getBody(), width, width / 2);
  }

  private static void notFound(ResponseEntity<byte[]> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(404);
    assertThat(new String(response.getBody(), StandardCharsets.UTF_8))
        .isEqualTo("{\"error\":\"not_found\"}");
  }

  private void publish() {
    ok(
        client
            .put()
            .uri("/api/me/record")
            .headers(h -> h.setBearerAuth(token))
            .body(Map.of("ridden", List.of(), "visited", List.of()))
            .retrieve()
            .toEntity(JsonNode.class),
        200);
  }

  private void withdraw() {
    var response =
        client
            .delete()
            .uri("/api/me/record")
            .headers(h -> h.setBearerAuth(token))
            .retrieve()
            .toBodilessEntity();
    assertThat(response.getStatusCode().value()).isEqualTo(204);
  }

  private void block(HttpMethod method, String blocker, String blocked) {
    var response =
        client
            .method(method)
            .uri("/api/people/{mark}/block", marks.get(blocked))
            .headers(h -> h.setBearerAuth(blocker))
            .retrieve()
            .toBodilessEntity();
    assertThat(response.getStatusCode().value()).isEqualTo(204);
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
  void outagesUseFixedErrors() throws Exception {
    s3.failNext(PutObjectRequest.class);
    error(send(token, TYPE, jpeg, null), 503, "photo_storage_unavailable");
    assertThat(ok(list(token), 200).isEmpty()).isTrue();
    long id = submitPhoto();
    for (String size : List.of("thumb", "full")) {
      s3.failNext(GetObjectRequest.class);
      var response = photo(token, id, size);
      assertThat(response.getStatusCode().value()).isEqualTo(503);
      assertThat(new String(response.getBody(), StandardCharsets.UTF_8))
          .isEqualTo("{\"error\":\"photo_storage_unavailable\"}");
      assertPhoto(photo(token, id, size), size);
    }
  }

  @Test
  void failureAfterBothImagesRollsBackSubmissionAndCount() throws Exception {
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
    error(send(token, TYPE, jpeg, null), 409, "storage");
    assertThat(s3.keys("sightings/" + failed.get() + "/")).hasSize(2);
    int before = s3.reads();
    notFound(photo(token, failed.get(), "thumb"));
    notFound(photo(token, failed.get(), "full"));
    assertThat(s3.reads()).isEqualTo(before);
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
