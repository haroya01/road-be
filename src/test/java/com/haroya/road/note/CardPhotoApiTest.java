package com.haroya.road.note;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.MediaType.IMAGE_JPEG;

import com.haroya.road.support.IntegrationTest;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;

@IntegrationTest
class CardPhotoApiTest extends CardScheduleFixture {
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
}
