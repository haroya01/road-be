package com.haroya.road.riders;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.storage.api.PhotoObjects;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RecordingController {
  static final String TYPE = "application/octet-stream";
  private static final long MAX_BYTES = 40_000_000;
  private static final Duration LIFETIME = Duration.ofMinutes(15);
  private static final DateTimeFormatter NAME =
      DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss").withZone(ZoneId.of("Asia/Tokyo"));
  private final Surveys surveys;
  private final RiderReports reports;
  private final PhotoObjects objects;
  private final Clock clock;

  RecordingController(Surveys surveys, RiderReports reports, PhotoObjects objects, Clock clock) {
    this.surveys = surveys;
    this.reports = reports;
    this.objects = objects;
    this.clock = clock;
  }

  record Request(String kind, Long bytes) {}

  record Upload(String name, URI url, String contentType) {}

  @PostMapping("/api/me/recordings")
  ResponseEntity<Upload> open(CurrentDevice device, @RequestBody Request request) {
    if (!surveys.contains(device.id())) throw new ApiException(HttpStatus.FORBIDDEN, "surveyor");
    check(request);
    return upload(request);
  }

  @PostMapping("/api/reports")
  ResponseEntity<Upload> report(@RequestBody Request request) {
    check(request);
    reports.take(request.bytes, clock.instant());
    return upload(request);
  }

  private static void check(Request request) {
    if (request.kind == null
        || !Set.of("field", "report").contains(request.kind)
        || request.bytes == null
        || request.bytes < 1
        || request.bytes > MAX_BYTES) throw ApiException.badRequest("recording");
  }

  private ResponseEntity<Upload> upload(Request request) {
    String name = NAME.format(clock.instant()) + "-" + UUID.randomUUID() + "." + request.kind;
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(
            new Upload(
                name,
                objects.presignUpload(
                    StoredRecordings.PREFIX + name, TYPE, request.bytes, LIFETIME),
                TYPE));
  }
}
