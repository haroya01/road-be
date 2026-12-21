package com.haroya.road.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.common.ApiException;
import com.haroya.road.storage.api.PhotoObjects;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.TestClock;
import com.haroya.road.support.TestS3;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;

@IntegrationTest
class S3PhotosTest {
  @Autowired PhotoObjects objects;
  @Autowired TestS3 s3;
  @Autowired S3Client client;
  @Autowired PhotoCleanup cleanup;
  @Autowired TestClock clock;

  @Test
  void aSignedGetReturnsJpegFromPrivateBucket() throws Exception {
    String key = "cards/1/" + UUID.randomUUID() + "/front-0.jpg";
    byte[] bytes = {1, 2, 3};
    objects.put(key, bytes);
    assertThat(objects.get(key)).hasValue(bytes);
    var url = objects.presign(key, Duration.ofSeconds(73));
    assertThat(url.getQuery()).contains("X-Amz-Expires=73", "X-Amz-Signature=");
    try (var http = HttpClient.newHttpClient()) {
      var response =
          http.send(
              HttpRequest.newBuilder(url).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.headers().firstValue("content-type")).contains("image/jpeg");
      assertThat(response.body()).isEqualTo(bytes);
    }
    objects.delete(key);
    assertThat(s3.keys(key)).isEmpty();
    assertThatThrownBy(() -> objects.get(key))
        .isInstanceOf(ApiException.class)
        .hasMessage("photo_storage_unavailable");
  }

  @Test
  void cleanupLeavesUnrelatedKeysInTheSamePrefix() {
    String key = "flags/unmanaged.jpg";
    objects.put(key, new byte[] {1});
    var modified = client.headObject(b -> b.bucket(s3.bucket).key(key)).lastModified();
    clock.set(modified.plus(Duration.ofDays(2)));
    cleanup.run();
    assertThat(objects.get(key)).isPresent();
    objects.delete(key);
  }

  @Test
  void cleanupSkipsRecentObjectsAndRetriesFailedDeletes() {
    String key = "flags/1/" + UUID.randomUUID() + ".jpg";
    objects.put(key, new byte[] {1});
    cleanup.run();
    assertThat(objects.get(key)).isPresent();
    var modified = client.headObject(b -> b.bucket(s3.bucket).key(key)).lastModified();
    clock.set(modified.plus(Duration.ofDays(1)));
    cleanup.run();
    assertThat(objects.get(key)).isPresent();
    clock.set(modified.plus(Duration.ofDays(1)).plusSeconds(1));
    s3.failNext(DeleteObjectRequest.class);
    cleanup.run();
    assertThat(objects.get(key)).isPresent();
    cleanup.run();
    assertThat(s3.keys(key)).isEmpty();
  }

  @Test
  void productionRequiresABucket() {
    var runner =
        new ApplicationContextRunner()
            .withUserConfiguration(PhotoConfiguration.class)
            .withPropertyValues("spring.profiles.active=prod", "photos.region=ap-northeast-1");
    runner.withPropertyValues("photos.bucket= ").run(context -> assertThat(context).hasFailed());
    runner
        .withPropertyValues("photos.bucket=road-example")
        .run(context -> assertThat(context).hasNotFailed());
  }
}
