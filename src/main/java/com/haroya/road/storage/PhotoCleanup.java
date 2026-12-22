package com.haroya.road.storage;

import com.haroya.road.storage.api.PhotoIndex;
import com.haroya.road.storage.api.PhotoObjects;
import com.haroya.road.storage.api.PhotoRetention;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Object;

@Component
@EnableScheduling
class PhotoCleanup {
  private static final Pattern PHOTO =
      Pattern.compile(
          "[a-z]+/[1-9][0-9]*/[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}(?:/[a-z]+(?:-[0-9]+)?)?[.]jpg");

  private final List<PhotoIndex> indexes;
  private final List<PhotoRetention> retention;
  private final S3Client s3;
  private final String bucket;
  private final PhotoObjects objects;
  private final Clock clock;

  PhotoCleanup(
      List<PhotoIndex> indexes,
      List<PhotoRetention> retention,
      S3Client s3,
      PhotoConfiguration.Settings settings,
      PhotoObjects objects,
      Clock clock) {
    this.indexes = indexes;
    this.retention = retention;
    this.s3 = s3;
    bucket = settings.bucket();
    this.objects = objects;
    this.clock = clock;
  }

  @Scheduled(initialDelay = 1, fixedDelay = 24, timeUnit = TimeUnit.HOURS)
  void run() {
    for (var archive : retention) archive.purge();
    var cutoff = clock.instant().minus(Duration.ofDays(1));
    for (var index : indexes) {
      try {
        for (var page : s3.listObjectsV2Paginator(b -> b.bucket(bucket).prefix(index.prefix()))) {
          var candidates =
              page.contents().stream()
                  .filter(o -> o.lastModified().isBefore(cutoff))
                  .map(S3Object::key)
                  .filter(PHOTO.asMatchPredicate())
                  .toList();
          if (candidates.isEmpty()) continue;
          var live = new HashSet<>(index.referenced(candidates));
          for (var archive : retention) live.addAll(archive.retained(candidates));
          for (String key : candidates) if (!live.contains(key)) objects.delete(key);
        }
      } catch (SdkException unavailable) {
        return;
      }
    }
  }
}
