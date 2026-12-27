package com.haroya.road.note;

import static com.haroya.road.note.CardMetaTest.CLOCK;
import static com.haroya.road.note.CardMetaTest.STATION;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.IMAGE_JPEG;

import com.haroya.road.config.UploadLimit;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.storage.api.PhotoObjects;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import com.haroya.road.support.TestS3;
import jakarta.persistence.EntityManager;
import jakarta.servlet.ServletContext;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@IntegrationTest
class CardScheduleTest {
  @Autowired TestS3 s3;
  @Autowired PhotoObjects objects;
  @Autowired S3CardImageStore index;
  @MockitoSpyBean CardImageStore store;
  @Autowired EntityManager em;
  @Autowired QueryContracts contracts;
  @Autowired JdbcTemplate jdbc;
  @Autowired JsonMapper json;
  @Autowired TestClock clock;
  private RestClient client;
  private RestClient photos;
  private DeviceFixture devices;
  private final List<String> authors = new ArrayList<>();
  private String token;
  private String authorMark;
  private ObjectNode meta;

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(CLOCK.instant());
    devices = new DeviceFixture(jdbc);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    photos = client.mutate().requestFactory(new JdkClientHttpRequestFactory()).build();
    token = register();
    meta =
        json.readTree(STATION)
            .asObject()
            .put("requestId", UUID.randomUUID().toString().toUpperCase(Locale.ROOT));
  }

  private String register() throws Exception {
    var issued = DeviceFixture.issue(jdbc, "card" + UUID.randomUUID().toString().substring(0, 7));
    String bearer = issued.path("token").asString();
    var hash = MessageDigest.getInstance("SHA-256").digest(bearer.getBytes(UTF_8));
    devices.track(hash);
    if (authors.isEmpty()) authorMark = issued.path("mark").asString();
    authors.add(devices.idFor(hash).toString());
    return bearer;
  }

  @AfterEach
  void cleanup() {
    for (String author : authors)
      jdbc.update("DELETE FROM cards WHERE author=UUID_TO_BIN(?)", author);
    devices.close();
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 12})
  void storesOrderedImagesAndUtcReceipt(int count) throws Exception {
    doAnswer(
            call -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              return call.callRealMethod();
            })
        .when(store)
        .put(anyLong(), any(), anyInt(), any());
    meta.put("message", "  駅  ");
    if (count > 0) meta.put("showPhotos", true).put("backPhotoCount", count);
    var receipt =
        created(contracts.capture("note-schedule-" + count, () -> post(token, count)).value());
    Instant publishAt = Instant.parse(receipt.get("publishAt").asString());
    assertThat(publishAt)
        .isBetween(
            Instant.parse("2027-01-31T15:00:00Z"), Instant.parse("2027-02-28T14:59:59.999Z"));
    long id = receipt.get("id").asLong();
    var row =
        jdbc.queryForMap(
            "SELECT * FROM cards WHERE id=? AND author=UUID_TO_BIN(?) AND request_hash=UNHEX(SHA2(?,256))",
            id,
            authors.getFirst(),
            authors.getFirst() + ":" + UUID.fromString(meta.get("requestId").asString()));
    assertThat(row)
        .containsEntry("back_photo_count", count)
        .containsEntry("kind", "station")
        .containsEntry("station_id", "s000001")
        .containsEntry("set_label", "駅")
        .containsEntry("message", "駅")
        .containsEntry("publish_at", LocalDateTime.ofInstant(publishAt, ZoneOffset.UTC))
        .containsEntry("show_photos", count > 0);
    assertImage(id, "front", 0, 640);
    assertImage(id, "thumb", 0, 320);
    for (int i = 0; i < count; i++) assertImage(id, "back", i, 10 + i);
    assertThat(images(id)).isEqualTo(count + 2);
    var keys = s3.keys("cards/" + id + "/");
    assertThat(index.referenced(keys)).containsExactlyInAnyOrderElementsOf(keys);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  void lateStationPublishesConsentedCoverAndBackWithTextAtTheScheduledInstant(int count)
      throws Exception {
    meta.put("writtenMonth", "2026-12").put("showPhotos", true).put("message", "駅");
    if (count > 0) meta.put("backPhotoCount", count);
    var receipt = created(post(token, count));
    var publishAt = Instant.parse(receipt.get("publishAt").asString());
    assertThat(publishAt).isAfter(CLOCK.instant()).isBefore(Instant.parse("2027-01-31T15:00:00Z"));
    clock.set(publishAt.minusMillis(1));
    assertThat(created(post(token, count))).isEqualTo(receipt);
    clock.set(publishAt);
    published(contracts.capture("note-schedule-replay", () -> post(token, count)).value(), receipt);
    clock.set(Instant.parse("2027-01-31T15:00:00Z"));
    published(post(token, count), receipt);
    assertThat(cards()).isOne();
    assertThat(images(receipt.get("id").asLong())).isEqualTo(2 + count);
    verify(store, times(2 + count)).put(anyLong(), any(), anyInt(), any());
  }

  @Test
  void generalCardPreservesPlacesAndAllowsLostResponseAfterMidnight() throws Exception {
    meta.put("kind", "story")
        .put("between", true)
        .putArray("stationIds")
        .add("s000002")
        .add("s000001");
    var receipt = created(post(token, 0));
    assertThat(receipt.get("publishAt")).isEqualTo(meta.get("publishAt"));
    assertThat(
            jdbc.queryForMap(
                "SELECT station_id,second_station_id,message FROM cards WHERE id=?",
                receipt.get("id").asLong()))
        .containsEntry("station_id", "s000002")
        .containsEntry("second_station_id", "s000001")
        .containsEntry("message", null);
    clock.set(Instant.parse("2027-01-01T15:00:00Z"));
    published(post(token, 0), receipt);
    meta.put("requestId", UUID.randomUUID().toString());
    rejected(post(token, 0), 400);
    assertThat(cards()).isOne();
  }

  @Test
  void scheduledStoryOpensWithItsPhotoRoutesAtTokyoMidnight() throws Exception {
    meta.put("kind", "story").put("message", "旅").put("showPhotos", true).put("backPhotoCount", 1);
    var receipt = created(post(token, 1));
    Instant midnight = Instant.parse(receipt.get("publishAt").asString());
    String viewer = register();
    var feed = client.mutate().defaultHeaders(h -> h.setBearerAuth(viewer)).build();
    String path = "/api/cards/stories?sort=new";
    clock.set(midnight.minusMillis(1));
    assertThat(feed.get().uri(path).retrieve().body(JsonNode.class).path("items")).isEmpty();
    clock.set(midnight);
    var story = feed.get().uri(path).retrieve().body(JsonNode.class).at("/items/0");
    assertThat(story.path("id")).isEqualTo(receipt.get("id"));
    assertThat(story.path("message").asString()).isEqualTo("旅");
    for (String field : List.of("/thumbUrl", "/imageUrl", "/backPhotoUrls/0")) {
      redirect(photos.get().uri(story.at(field).asString()).retrieve().toEntity(byte[].class));
    }
  }

  @Test
  void stationlessMonthRequiresNextTokyoMidnight() throws Exception {
    meta.put("kind", "month").putArray("stationIds");
    meta.put("publishAt", "2027-01-01T14:59:59Z");
    rejected(post(token, 0), 400);
    assertThat(cards()).isZero();
    meta.put("publishAt", "2027-01-01T15:00:00Z");
    var receipt = created(post(token, 0));
    assertThat(
            jdbc.queryForMap(
                "SELECT station_id,second_station_id FROM cards WHERE id=?",
                receipt.get("id").asLong()))
        .containsEntry("station_id", null)
        .containsEntry("second_station_id", null);
  }

  @Test
  void scopesRequestsToAuthorAndProtectsAgainstChangedContent() throws Exception {
    var first = created(post(token, 0));
    assertThat(created(post(register(), 0)).get("id")).isNotEqualTo(first.get("id"));
    meta.put("message", "changed");
    requestIdError(post(token, 0), 409);
    meta.remove("message");
    requestIdError(post(token, 0, jpeg(641)), 409);
    assertThat(created(post(token, 0))).isEqualTo(first);
    assertThat(cards()).isOne();
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/cards/schedules", "/api/sightings", "/api/flags"})
  void incompleteBodiesDoNotBlockAnotherUpload(
      String path, @LocalServerPort int port, @Autowired ServletContext context) throws Exception {
    var directory = ((File) context.getAttribute(ServletContext.TEMPDIR)).toPath();
    var multipart = !path.equals("/api/flags");
    try (var first = new Socket("localhost", port);
        var second = new Socket("localhost", port)) {
      for (var socket : List.of(first, second)) {
        socket.setSoTimeout(10000);
        String type = multipart ? "multipart/form-data; boundary=chunk" : "application/json";
        var out = socket.getOutputStream();
        out.write(
            ("POST "
                    + path
                    + " HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer "
                    + token
                    + "\r\nContent-Type: "
                    + type
                    + "\r\nContent-Length: 200000\r\nExpect: 100-continue\r\n\r\n")
                .getBytes(UTF_8));
        var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), UTF_8));
        assertThat(reader.readLine()).startsWith("HTTP/1.1 100");
        if (multipart)
          out.write(
              ("--chunk\r\nContent-Disposition: form-data; name=\"image\"; filename=\"x.jpg\"\r\n\r\n")
                  .getBytes(UTF_8));
        out.write(new byte[65536]);
      }
      if (multipart)
        Awaitility.await()
            .until(
                () -> {
                  try (var files = Files.list(directory)) {
                    return files.filter(f -> f.getFileName().toString().endsWith(".tmp")).count()
                        == 2;
                  }
                });
      created(post(token, 0));
    }
    Awaitility.await()
        .until(
            () -> {
              try (var files = Files.list(directory)) {
                return files.noneMatch(f -> f.getFileName().toString().endsWith(".tmp"));
              }
            });
    created(post(token, 0));
    assertThat(cards()).isOne();
  }

  @Test
  void waitsForConversionThenReturnsRetryableFailure(@Autowired UploadLimit limit)
      throws Exception {
    try (var first = limit.acquire(new MockHttpServletResponse());
        var second = limit.acquire(new MockHttpServletResponse())) {
      var start = System.nanoTime();
      var busy = post(token, 0);
      assertThat(Duration.ofNanos(System.nanoTime() - start))
          .isGreaterThanOrEqualTo(Duration.ofSeconds(10));
      assertThat(busy.getStatusCode().value()).isEqualTo(503);
      assertThat(busy.getHeaders().getFirst("Retry-After")).isEqualTo("2");
      assertThat(busy.getBody().get("error").asString()).isEqualTo("upload_busy");
      assertThat(cards()).isZero();
    }
    created(post(token, 0));
    assertThat(cards()).isOne();
  }

  @Test
  void concurrentRetransmissionCommitsOnlyOneCard() throws Exception {
    meta.put("showPhotos", true).put("backPhotoCount", 1);
    var staged = ConcurrentHashMap.<Long>newKeySet();
    var start = new CyclicBarrier(2);
    var bothUploaded = new CyclicBarrier(2);
    doAnswer(
            call -> {
              var result = call.callRealMethod();
              staged.add(call.getArgument(0, Long.class));
              bothUploaded.await(10, TimeUnit.SECONDS);
              return result;
            })
        .when(store)
        .put(anyLong(), eq("back"), eq(0), any());
    Callable<JsonNode> upload =
        () -> {
          start.await(10, TimeUnit.SECONDS);
          return created(post(token, 1));
        };
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(upload);
      var second = executor.submit(upload);
      var receipt = first.get(20, TimeUnit.SECONDS);
      assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(receipt);
      assertThat(cards()).isOne();
      long id = receipt.get("id").asLong();
      assertThat(images(id)).isEqualTo(3);
      assertThat(staged).hasSize(2).contains(id);
      assertThat(s3.keys("cards/" + id + "/")).hasSize(3);
      staged.remove(id);
      assertThat(s3.keys("cards/" + staged.iterator().next() + "/")).isEmpty();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"2027-02", "2026-13", "2026-1", "2026-12-01"})
  void rejectsInvalidMonth(String value) throws Exception {
    meta.put("writtenMonth", value);
    rejected(contracts.capture("note-schedule-invalid", () -> post(token, 0)).value(), 400);
    assertThat(cards()).isZero();
  }

  @Test
  void namesBannedWordsAndStoresNothing() throws Exception {
    meta.put("message", "死ね");
    var response = post(token, 0);
    rejected(response, 400);
    assertThat(response.getBody().path("error").asString()).isEqualTo("banned_words");
    assertThat(cards()).isZero();
  }

  @Test
  void requiresAuthenticationAndFullRequestId() throws Exception {
    rejected(contracts.capture("note-schedule-anonymous", () -> post("", 0)).value(), 401);
    meta.remove("requestId");
    requestIdError(post(token, 0), 400);
    meta.put("requestId", "1-1-1-1-1");
    requestIdError(post(token, 0), 400);
    assertThat(cards()).isZero();
  }

  @Test
  void rejectsThirteenthBackOversizeAndBadImages() throws Exception {
    meta.put("showPhotos", true).put("backPhotoCount", 13);
    rejected(post(token, 13), 413);
    meta.put("backPhotoCount", 1);
    rejected(post(token, 1, new byte[1_500_001]), 413);
    rejected(post(token, 1, new byte[] {1}), 400);
    rejected(post(token, 0), 400);
    assertThat(cards()).isZero();
    created(post(token, 1, Arrays.copyOf(jpeg(640), 1_500_000)));
  }

  @Test
  void backFailureDiscardsEarlierUploadsWithoutInsertingACard() throws Exception {
    var failedId = new AtomicLong();
    meta.put("showPhotos", true).put("backPhotoCount", 1);
    doAnswer(
            call -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              failedId.set(call.getArgument(0, Long.class));
              throw new IllegalStateException("back storage failed");
            })
        .doCallRealMethod()
        .when(store)
        .put(anyLong(), eq("back"), eq(0), any());
    assertThat(
            contracts
                .capture("note-schedule-rollback", () -> post(token, 1))
                .value()
                .getStatusCode()
                .value())
        .isEqualTo(500);
    assertThat(failedId.get()).isPositive();
    assertThat(cards()).isZero();
    assertThat(images(failedId.get())).isZero();
    assertThat(s3.keys("cards/" + failedId.get() + "/")).isEmpty();
    assertThat(store.presign(failedId.get(), "front", 0)).isEmpty();
    var receipt = created(post(token, 1));
    assertThat(images(receipt.get("id").asLong())).isEqualTo(3);
  }

  @Test
  void failedAttachmentRollsBackBothTablesAndDiscardsTheFiles() throws Exception {
    var failedId = new AtomicLong();
    doAnswer(
            call -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
              call.callRealMethod();
              List<CardImageStore.Uploaded> pictures = call.getArgument(0);
              failedId.set(pictures.getFirst().card());
              throw new IllegalStateException("attachment failed");
            })
        .when(AopTestUtils.<CardImageStore>getUltimateTargetObject(store))
        .attach(any());
    assertThat(post(token, 0).getStatusCode().value()).isEqualTo(500);
    assertThat(failedId.get()).isPositive();
    assertThat(cards()).isZero();
    assertThat(images(failedId.get())).isZero();
    assertThat(s3.keys("cards/" + failedId.get() + "/")).isEmpty();
  }

  @Test
  void accountRemovedDuringUploadCannotPublish() throws Exception {
    var owner = DeviceFixture.issue(jdbc, "departing");
    var mark = owner.path("mark").asString();
    var staged = new AtomicLong();
    try {
      doAnswer(
              call -> {
                var result = call.callRealMethod();
                staged.set(call.getArgument(0, Long.class));
                jdbc.update("delete from devices where mark=?", mark);
                return result;
              })
          .when(store)
          .put(anyLong(), eq("thumb"), eq(0), any());
      rejected(post(owner.path("token").asString(), 0), 401);
      assertThat(staged.get()).isPositive();
      assertThat(images(staged.get())).isZero();
      assertThat(s3.keys("cards/" + staged.get() + "/")).isEmpty();
    } finally {
      jdbc.update("delete from devices where mark=?", mark);
    }
  }

  @Test
  void mineReturnsOnlyDeviceReceiptsAtTheExactPublicationBoundary() throws Exception {
    meta.put("showPhotos", true).put("backPhotoCount", 1);
    var station = created(post(token, 1));
    var publishAt = Instant.parse(station.get("publishAt").asString());
    meta.put("requestId", UUID.randomUUID().toString()).put("kind", "story");
    var story = created(post(token, 1));
    created(post(register(), 1));

    clock.set(publishAt.minusMillis(1));
    story.asObject().put("status", "published");
    assertThat(receipts(contracts.capture("note-mine-list", () -> mine(token)).value()))
        .containsExactly(station, story);
    clock.set(publishAt);
    station.asObject().put("status", "published");
    assertThat(receipts(mine(token))).containsExactly(station, story);
    clock.set(publishAt.plusMillis(1));
    assertThat(receipts(mine(token))).containsExactly(station, story);
  }

  @Test
  void ownerSeesEverySharedCardWithItsPicturesBeforeAndAfterPublication() throws Exception {
    meta.put("showPhotos", true).put("backPhotoCount", 2).put("message", "雪の朝");
    var receipt = created(post(token, 2));
    long id = receipt.get("id").asLong();
    var scheduled = contracts.capture("note-shared-list", () -> shared(token, null)).value();
    assertThat(scheduled.getHeaders().getCacheControl()).isEqualTo("no-store");
    var item = scheduled.getBody().at("/items/0");
    assertThat(item.path("id").asLong()).isEqualTo(id);
    assertThat(item.path("status").asString()).isEqualTo("scheduled");
    assertThat(item.path("hidden").asBoolean()).isFalse();
    assertThat(item.path("message").asString()).isEqualTo("雪の朝");
    assertThat(item.path("stationIds").size()).isEqualTo(meta.path("stationIds").size());
    assertThat(item.path("backPhotoUrls").size()).isEqualTo(2);
    for (String url :
        List.of(
            item.path("thumbUrl").asString(),
            item.path("imageUrl").asString(),
            item.at("/backPhotoUrls/1").asString()))
      assertThat(
              client
                  .get()
                  .uri(URI.create(url))
                  .retrieve()
                  .toEntity(byte[].class)
                  .getStatusCode()
                  .value())
          .isEqualTo(200);
    missingPhoto(photo(id, "image"));
    assertThat(shared(register(), null).getBody().path("items").isEmpty()).isTrue();

    clock.set(Instant.parse(receipt.get("publishAt").asString()));
    jdbc.update("UPDATE cards SET moderation_hidden=true WHERE id=?", id);
    var hidden = shared(token, null).getBody().at("/items/0");
    assertThat(hidden.path("status").asString()).isEqualTo("published");
    assertThat(hidden.path("hidden").asBoolean()).isTrue();
    assertThat(hidden.path("imageUrl").isString()).isTrue();

    assertThat(withdraw(token, id).getStatusCode().value()).isEqualTo(204);
    assertThat(
            contracts
                .capture("note-shared-empty", () -> shared(token, null))
                .value()
                .getBody()
                .path("items")
                .isEmpty())
        .isTrue();
    assertThat(
            contracts
                .capture("note-shared-anonymous", () -> shared("", null))
                .value()
                .getStatusCode()
                .value())
        .isEqualTo(401);
  }

  @Test
  void sharedCardsPageWithoutGapsOrRepeats() throws Exception {
    register();
    jdbc.update(
        """
        insert into cards(author,request_hash,fingerprint,kind,set_label,show_photos,back_photo_count,publish_at)
        with recursive ids(n) as (select 1 union all select n+1 from ids where n<512)
        select uuid_to_bin(?),random_bytes(32),random_bytes(32),'story','旅',false,0,
               timestampadd(minute,n,'2026-01-01') from ids
        """,
        authors.getLast());
    var ids = new HashSet<Long>();
    for (int i = 0; i < 13; i++) {
      meta.put("requestId", UUID.randomUUID().toString());
      ids.add(created(post(token, 0)).get("id").asLong());
    }
    var first = shared(token, null).getBody();
    assertThat(first.path("items").size()).isEqualTo(12);
    var next = first.path("nextCursor").asString();
    var captured = contracts.capture("note-shared-next", () -> shared(token, next));
    var second = captured.value().getBody();
    assertThat(second.path("nextCursor").isNull()).isTrue();
    var seen = new ArrayList<Long>();
    for (var page : List.of(first, second))
      page.path("items").forEach(item -> seen.add(item.path("id").asLong()));
    assertThat(seen).hasSize(13).containsExactlyInAnyOrderElementsOf(ids);

    var cursor = CardCursor.decode(next);
    var author = jdbc.queryForObject("select uuid_to_bin(?)", byte[].class, authors.getFirst());
    var plan =
        jdbc.queryForMap(
            "EXPLAIN " + captured.queries().get(1).sql(),
            author,
            cursor.publishAt(),
            cursor.publishAt(),
            cursor.id(),
            13);
    assertThat(plan).containsEntry("key", "cards_author_publication");
    assertThat(String.valueOf(plan.get("Extra"))).doesNotContain("filesort");
  }

  private ResponseEntity<JsonNode> shared(String bearer, String cursor) {
    var call =
        client
            .get()
            .uri(
                builder ->
                    builder
                        .path("/api/cards/mine/shared")
                        .queryParamIfPresent("cursor", Optional.ofNullable(cursor))
                        .build());
    if (!bearer.isEmpty()) call.headers(h -> h.setBearerAuth(bearer));
    return call.retrieve().toEntity(JsonNode.class);
  }

  @Test
  void replacementDeviceCannotMatchOrWithdrawTheOriginalEvenWithTheSameRequestId()
      throws Exception {
    var original = created(post(token, 0));
    String replacement = register();
    assertThat(receipts(contracts.capture("note-mine-empty", () -> mine(replacement)).value()))
        .isEmpty();
    var copy = created(post(replacement, 0));
    assertThat(copy.get("id")).isNotEqualTo(original.get("id"));
    assertThat(receipts(mine(replacement))).containsExactly(copy);
    long id = original.get("id").asLong();
    notFound(contracts.capture("note-withdraw-other", () -> withdraw(replacement, id)).value());
    assertThat(receipts(mine(token))).containsExactly(original);
    assertThat(images(id)).isEqualTo(2);
  }

  @Test
  void withdrawsPublishedCardWithAllImagesAndLikesOnlyOnce() throws Exception {
    meta.put("showPhotos", true).put("backPhotoCount", 2);
    var receipt = created(post(token, 2));
    long id = receipt.get("id").asLong();
    clock.set(Instant.parse(receipt.get("publishAt").asString()));
    register();
    jdbc.update(
        "INSERT INTO card_likes (card_id, device_id) VALUES (?, UUID_TO_BIN(?))",
        id,
        authors.getLast());
    assertThat(images(id)).isEqualTo(4);
    assertThat(s3.keys("cards/" + id + "/")).hasSize(4);
    var response = contracts.capture("note-withdraw-present", () -> withdraw(token, id)).value();
    assertThat(response.getStatusCode().value()).isEqualTo(204);
    assertThat(response.getBody()).isNull();
    assertThat(s3.keys("cards/" + id + "/")).isEmpty();
    assertThat(store.presign(id, "front", 0)).isEmpty();
    notFound(contracts.capture("note-withdraw-absent", () -> withdraw(token, id)).value());
    assertThat(receipts(mine(token))).isEmpty();
    assertThat(images(id)).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM card_likes WHERE card_id=?", Integer.class, id))
        .isZero();
  }

  @Test
  void uploadOutageRollsBack() throws Exception {
    s3.failNext(PutObjectRequest.class);
    var result = post(token, 0);
    rejected(result, 503);
    assertThat(result.getBody().path("error").asString()).isEqualTo("photo_storage_unavailable");
    assertThat(cards()).isZero();
  }

  @ParameterizedTest
  @CsvSource({"image,front-0", "thumb,thumb-0", "back/0,back-0"})
  void redirectsOnlyFromPublicationUntilWithdrawal(String path, String object) throws Exception {
    meta.put("showPhotos", true).put("backPhotoCount", 1);
    var receipt = created(post(token, 1));
    long id = receipt.get("id").asLong();
    var publish = Instant.parse(receipt.get("publishAt").asString());
    clock.set(publish.minusMillis(1));
    missingPhoto(contracts.capture("note-photo-unavailable", () -> photo(id, path)).value());
    clock.set(publish);
    int reads = s3.reads();
    redirect(contracts.capture("note-photo-first", () -> photo(id, path)).value());
    var scope = "note-photo-" + path.split("/")[0];
    var location = redirect(contracts.capture(scope, () -> photo(id, path)).value());
    assertThat(location.getPath()).contains("/cards/" + id + "/").endsWith("/" + object + ".jpg");
    assertThat(s3.reads()).isEqualTo(reads);
    assertThat(withdraw(token, id).getStatusCode().value()).isEqualTo(204);
    missingPhoto(contracts.capture("note-photo-unavailable", () -> photo(id, path)).value());
  }

  @Test
  void hidingStopsNewRedirectsButIssuedUrlsRemainValidUntilExpiry(
      @Autowired TransactionTemplate transaction) throws Exception {
    meta.put("showPhotos", true).put("backPhotoCount", 1);
    var receipt = created(post(token, 1));
    long id = receipt.get("id").asLong();
    clock.set(Instant.parse(receipt.get("publishAt").asString()));
    var issued =
        transaction.execute(
            status -> {
              jdbc.update("UPDATE cards SET moderation_hidden=true WHERE id=?", id);
              return redirect(photo(id, "image"));
            });
    for (String path : List.of("image", "thumb", "back/0"))
      missingPhoto(contracts.capture("note-photo-unavailable", () -> photo(id, path)).value());
    var response = client.get().uri(issued).retrieve().toEntity(byte[].class);
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(response.getHeaders().getContentType()).isEqualTo(IMAGE_JPEG);
    assertThat(ImageIO.read(new ByteArrayInputStream(response.getBody())).getWidth())
        .isEqualTo(640);
    jdbc.update("UPDATE cards SET moderation_hidden=false WHERE id=?", id);
    redirect(photo(id, "image"));
  }

  @Test
  void backRequiresConsentAndAZeroBasedPositionWithinTheDeclaredCount() throws Exception {
    meta.put("showPhotos", true).put("backPhotoCount", 12);
    var receipt = created(post(token, 12));
    long id = receipt.get("id").asLong();
    clock.set(Instant.parse(receipt.get("publishAt").asString()));
    assertThat(redirect(photo(id, "back/11")).getPath()).endsWith("/back-11.jpg");
    for (String n : List.of("-1", "12"))
      missingPhoto(
          contracts.capture("note-photo-unavailable", () -> photo(id, "back/" + n)).value());
    for (String n : List.of("2147483648", "x"))
      missingPhoto(contracts.capture("note-photo-invalid", () -> photo(id, "back/" + n)).value());
    jdbc.update("UPDATE cards SET back_photo_count=1 WHERE id=?", id);
    missingPhoto(photo(id, "back/1"));
    jdbc.update("UPDATE cards SET show_photos=false WHERE id=?", id);
    missingPhoto(photo(id, "back/0"));
    redirect(photo(id, "image"));
    redirect(photo(id, "thumb"));
  }

  @Test
  void anonymousPhotoUrlsCannotEnforcePersonalBlocks() throws Exception {
    var receipt = created(post(token, 0));
    long id = receipt.get("id").asLong();
    clock.set(Instant.parse(receipt.get("publishAt").asString()));
    String viewer = register();
    var viewerClient = client.mutate().defaultHeaders(h -> h.setBearerAuth(viewer)).build();
    String path = "/api/people/{mark}/block";
    try {
      assertThat(
              viewerClient
                  .put()
                  .uri(path, authorMark)
                  .retrieve()
                  .toBodilessEntity()
                  .getStatusCode()
                  .value())
          .isEqualTo(204);
      redirect(photo(id, "image"));
      missingPhoto(photo(id, "back/0"));
    } finally {
      assertThat(
              viewerClient
                  .delete()
                  .uri(path, authorMark)
                  .retrieve()
                  .toBodilessEntity()
                  .getStatusCode()
                  .value())
          .isEqualTo(204);
    }
  }

  private ResponseEntity<byte[]> photo(long id, String path) {
    return photos.get().uri("/api/cards/{id}/" + path, id).retrieve().toEntity(byte[].class);
  }

  private static URI redirect(ResponseEntity<byte[]> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(302);
    assertThat(response.getBody()).isNull();
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    URI location = response.getHeaders().getLocation();
    assertThat(location.getQuery()).contains("X-Amz-Expires=300&", "X-Amz-Signature=");
    return location;
  }

  private void missingPhoto(ResponseEntity<byte[]> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(404);
    assertThat(response.getHeaders().getLocation()).isNull();
    assertThat(json.readTree(response.getBody()).path("error").asString()).isEqualTo("not_found");
  }

  @Test
  void onlySignsPublishedImagesAndFailedDeleteCannotReissue() throws Exception {
    var receipt = created(post(token, 0));
    long id = receipt.get("id").asLong();
    var publish = Instant.parse(receipt.get("publishAt").asString());
    clock.set(publish.minusMillis(1));
    assertThat(store.presign(id, "front", 0)).isEmpty();
    clock.set(publish);
    int before = s3.reads();
    var url = store.presign(id, "front", 0).orElseThrow();
    assertThat(url.getQuery()).contains("X-Amz-Expires=300");
    assertThat(url.getPath()).endsWith("/front-0.jpg");
    assertThat(store.presign(id, "back", 0)).isEmpty();
    assertThat(s3.reads()).isEqualTo(before);
    s3.failNext(DeleteObjectRequest.class);
    assertThat(withdraw(token, id).getStatusCode().value()).isEqualTo(204);
    assertThat(s3.keys("cards/" + id + "/")).hasSize(1);
    assertThat(store.presign(id, "front", 0)).isEmpty();
    assertThat(store.presign(id, "thumb", 0)).isEmpty();
    assertThat(receipts(mine(token))).isEmpty();
  }

  @Test
  void firstPublicViewReplacesTheUploadedObjectSoItsTimestampStaysPrivate() throws Exception {
    var receipt = created(post(token, 0));
    long id = receipt.get("id").asLong();
    var uploaded = s3.keys("cards/" + id + "/");
    clock.set(Instant.parse(receipt.get("publishAt").asString()));
    s3.failNext(CopyObjectRequest.class);
    assertThat(photo(id, "image").getStatusCode().value()).isEqualTo(503);
    assertThat(s3.keys("cards/" + id + "/")).isEqualTo(uploaded);
    var urls = new ArrayList<String>();
    try (var pool = Executors.newFixedThreadPool(2)) {
      var start = new CyclicBarrier(2);
      Callable<String> view =
          () -> {
            start.await(10, TimeUnit.SECONDS);
            return redirect(photo(id, "image")).getPath();
          };
      for (var result : List.of(pool.submit(view), pool.submit(view)))
        urls.add(result.get(20, TimeUnit.SECONDS));
    }
    urls.add(redirect(photo(id, "image")).getPath());
    assertThat(urls).allMatch(urls.getFirst()::equals);
    assertThat(uploaded).noneMatch(key -> urls.getFirst().endsWith(key));
    var stored = s3.keys("cards/" + id + "/");
    assertThat(stored)
        .hasSize(2)
        .filteredOn(uploaded::contains)
        .singleElement()
        .asString()
        .endsWith("thumb-0.jpg");
    var owned = shared(token, null).getBody().at("/items/0/imageUrl").asString();
    assertThat(client.get().uri(URI.create(owned)).retrieve().toEntity(byte[].class).getBody())
        .isNotEmpty();
  }

  @Test
  void identifiersDoNotRevealUploadOrder() throws Exception {
    var ids = new ArrayList<Long>();
    for (int i = 0; i < 6; i++) {
      meta.put("requestId", UUID.randomUUID().toString());
      ids.add(created(post(token, 0)).get("id").asLong());
    }
    assertThat(ids).doesNotHaveDuplicates().allMatch(id -> id > 0 && id < 1L << 53);
    for (int i = 1; i < ids.size(); i++)
      assertThat(Math.abs(ids.get(i) - ids.get(i - 1))).isGreaterThan(1000);
  }

  @Test
  void signedLifetimeMustFitS3Limits(
      @Autowired java.time.Clock time, @Autowired PlatformTransactionManager manager)
      throws Exception {
    assertThatThrownBy(
            () ->
                new S3CardImageStore(
                    em, objects, time, Duration.ofMillis(999), () -> java.util.Set.of(), manager))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new S3CardImageStore(
                    em,
                    objects,
                    time,
                    Duration.ofDays(7).plusSeconds(1),
                    () -> java.util.Set.of(),
                    manager))
        .isInstanceOf(IllegalArgumentException.class);
    var receipt = created(post(token, 0));
    long id = receipt.get("id").asLong();
    clock.set(Instant.parse(receipt.get("publishAt").asString()));
    var shortLived =
        new S3CardImageStore(
            em, objects, time, Duration.ofSeconds(1), () -> java.util.Set.of(), manager);
    assertThat(shortLived.presign(id, "thumb", 0).orElseThrow().getQuery())
        .contains("X-Amz-Expires=1&");
  }

  @Test
  void rolledBackWithdrawalNeverDeletes(
      @Autowired CardSchedules schedules, @Autowired TransactionTemplate transaction)
      throws Exception {
    var receipt = created(post(token, 0));
    long id = receipt.get("id").asLong();
    transaction.executeWithoutResult(
        status -> {
          schedules.withdraw(UUID.fromString(authors.getFirst()), id);
          em.flush();
          assertThat(s3.keys("cards/" + id + "/")).hasSize(2);
          status.setRollbackOnly();
        });
    assertThat(s3.keys("cards/" + id + "/")).hasSize(2);
    assertThat(images(id)).isEqualTo(2);
  }

  @Test
  void cancellationHoldsTheCardLockAcrossThePublicationBoundary(
      @Autowired CardSchedules schedules, @Autowired TransactionTemplate transaction)
      throws Exception {
    var receipt = created(post(token, 0));
    long id = receipt.get("id").asLong();
    var publishAt = Instant.parse(receipt.get("publishAt").asString());
    var competing = new TransactionTemplate(transaction.getTransactionManager());
    competing.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    clock.set(publishAt.minusMillis(1));
    transaction.executeWithoutResult(
        status -> {
          schedules.withdraw(UUID.fromString(authors.getFirst()), id);
          clock.set(publishAt);
          assertThatThrownBy(
                  () ->
                      competing.executeWithoutResult(
                          other ->
                              jdbc.queryForList(
                                  "SELECT id FROM cards WHERE id=? AND publish_at<=? FOR UPDATE NOWAIT",
                                  id,
                                  LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))))
              .rootCause()
              .isInstanceOfSatisfying(
                  SQLException.class, e -> assertThat(e.getErrorCode()).isEqualTo(3572));
        });
    assertThat(receipts(mine(token))).isEmpty();
    assertThat(images(id)).isZero();
  }

  @Test
  void concurrentCancellationsJustBeforePublicationLeaveNothingToPublish() throws Exception {
    var receipt = created(post(token, 0));
    long id = receipt.get("id").asLong();
    var publishAt = Instant.parse(receipt.get("publishAt").asString());
    clock.set(publishAt.minusMillis(1));
    var start = new CyclicBarrier(2);
    Callable<Integer> cancel =
        () -> {
          start.await(10, TimeUnit.SECONDS);
          return withdraw(token, id).getStatusCode().value();
        };
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(cancel);
      var second = executor.submit(cancel);
      assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(204, 404);
    }
    clock.set(publishAt);
    assertThat(receipts(mine(token))).isEmpty();
    assertThat(cards()).isZero();
    assertThat(images(id)).isZero();
  }

  @Test
  void mineAndWithdrawalRequireAuthentication() throws Exception {
    var receipt = created(post(token, 0));
    long id = receipt.get("id").asLong();
    rejected(contracts.capture("note-mine-anonymous", () -> mine("")).value(), 401);
    rejected(contracts.capture("note-withdraw-anonymous", () -> withdraw("", id)).value(), 401);
    assertThat(cards()).isOne();
  }

  private ResponseEntity<JsonNode> mine(String bearer) {
    var request = client.get().uri("/api/cards/mine");
    if (!bearer.isEmpty()) request.headers(h -> h.setBearerAuth(bearer));
    return request.retrieve().toEntity(JsonNode.class);
  }

  private ResponseEntity<JsonNode> withdraw(String bearer, long id) {
    var request = client.delete().uri("/api/cards/{id}", id);
    if (!bearer.isEmpty()) request.headers(h -> h.setBearerAuth(bearer));
    return request.retrieve().toEntity(JsonNode.class);
  }

  private static Collection<JsonNode> receipts(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    return response.getBody().asArray().values();
  }

  private static void notFound(ResponseEntity<JsonNode> response) {
    rejected(response, 404);
    assertThat(response.getBody().path("error").asString()).isEqualTo("not_found");
  }

  private int cards() {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM cards WHERE author=UUID_TO_BIN(?)",
        Integer.class,
        authors.getFirst());
  }

  private int images(long id) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM card_images WHERE card_id=?", Integer.class, id);
  }

  private void assertImage(long id, String role, int position, int width) throws IOException {
    String key =
        jdbc.queryForObject(
            "SELECT object_key FROM card_images WHERE card_id=? AND role=? AND position=?",
            String.class,
            id,
            role,
            position);
    assertThat(key).startsWith("cards/" + id + "/").endsWith("/" + role + "-" + position + ".jpg");
    byte[] data = objects.get(key).orElseThrow();
    assertThat(ImageIO.read(new ByteArrayInputStream(data)).getWidth()).isEqualTo(width);
    assertThat(data.length).isLessThan(1_500_000);
  }

  private static byte[] jpeg(int width) throws IOException {
    var bytes = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(width, 16, BufferedImage.TYPE_INT_RGB), "jpeg", bytes);
    return bytes.toByteArray();
  }

  private ResponseEntity<JsonNode> post(String bearer, int count) throws Exception {
    return post(bearer, count, photo(640, count));
  }

  private static byte[] photo(int width, int count) throws IOException {
    byte[] bytes = jpeg(width);
    return count == 12 ? Arrays.copyOf(bytes, 1_500_000) : bytes;
  }

  private ResponseEntity<JsonNode> post(String bearer, int count, byte[] front) throws Exception {
    var parts = new LinkedMultiValueMap<String, HttpEntity<byte[]>>();
    var headers = new HttpHeaders();
    headers.setContentType(APPLICATION_JSON);
    parts.add("meta", new HttpEntity<>(json.writeValueAsBytes(meta), headers));
    parts.add("image", image("image", "card.jpg", front));
    for (int i = 0; i < count; i++)
      parts.add("backPhotos", image("backPhotos", "back-" + i + ".jpg", photo(10 + i, count)));
    var request = client.post().uri("/api/cards/schedules");
    if (!bearer.isEmpty()) request.headers(h -> h.setBearerAuth(bearer));
    return request.body(parts).retrieve().toEntity(JsonNode.class);
  }

  private static HttpEntity<byte[]> image(String part, String filename, byte[] bytes) {
    var headers = new HttpHeaders();
    headers.setContentType(IMAGE_JPEG);
    headers.setContentDispositionFormData(part, filename);
    return new HttpEntity<>(bytes, headers);
  }

  private static JsonNode created(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(201);
    var receipt = response.getBody();
    assertThat(receipt.propertyNames())
        .containsExactlyInAnyOrder("id", "status", "publishAt", "hidden");
    assertThat(receipt.get("status").asString()).isEqualTo("scheduled");
    return receipt;
  }

  private static void published(ResponseEntity<JsonNode> response, JsonNode original) {
    assertThat(response.getStatusCode().value()).isEqualTo(201);
    assertThat(response.getBody())
        .isEqualTo(original.deepCopy().asObject().put("status", "published"));
  }

  private static void requestIdError(ResponseEntity<JsonNode> response, int code) {
    rejected(response, code);
    assertThat(response.getBody().path("error").asString()).isEqualTo("request_id");
  }

  private static void rejected(ResponseEntity<JsonNode> response, int code) {
    assertThat(response.getStatusCode().value()).isEqualTo(code);
    assertThat(response.getBody().path("error").isString()).isTrue();
  }
}
