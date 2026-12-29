package com.haroya.road.note;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

import com.haroya.road.config.UploadLimit;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.support.IntegrationTest;
import jakarta.servlet.ServletContext;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class CardUploadApiTest extends CardScheduleFixture {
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
  void uploadOutageRollsBack() throws Exception {
    s3.failNext(PutObjectRequest.class);
    var result = post(token, 0);
    rejected(result, 503);
    assertThat(result.getBody().path("error").asString()).isEqualTo("photo_storage_unavailable");
    assertThat(cards()).isZero();
  }
}
