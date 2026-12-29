package com.haroya.road.note;

import static com.haroya.road.note.CardMetaTest.CLOCK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.haroya.road.support.IntegrationTest;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class CardScheduleTest extends CardScheduleFixture {
  @Autowired S3CardImageStore index;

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

  private static void published(ResponseEntity<JsonNode> response, JsonNode original) {
    assertThat(response.getStatusCode().value()).isEqualTo(201);
    assertThat(response.getBody())
        .isEqualTo(original.deepCopy().asObject().put("status", "published"));
  }

  private static void requestIdError(ResponseEntity<JsonNode> response, int code) {
    rejected(response, code);
    assertThat(response.getBody().path("error").asString()).isEqualTo("request_id");
  }
}
