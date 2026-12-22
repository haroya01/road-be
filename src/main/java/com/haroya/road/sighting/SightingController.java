package com.haroya.road.sighting;

import com.haroya.road.config.UploadLimit;
import com.haroya.road.device.api.CurrentDevice;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
class SightingController {
  private final SightingRepository sightings;
  private final SightingPhotoStore photos;
  private final Clock clock;
  private final UploadLimit uploads;
  private final Set<String> types;

  SightingController(
      SightingRepository sightings, SightingPhotoStore photos, Clock clock, UploadLimit uploads)
      throws IOException {
    this.photos = photos;
    this.sightings = sightings;
    this.clock = clock;
    this.uploads = uploads;
    types =
        Set.copyOf(
            new ClassPathResource("sighting-types.txt")
                .getContentAsString(StandardCharsets.UTF_8)
                .lines()
                .toList());
  }

  @GetMapping("/api/me/sightings")
  List<Sighting.Item> mine(CurrentDevice device) {
    return sightings.mine(device.id());
  }

  @GetMapping("/api/sightings/{id}/photo")
  ResponseEntity<byte[]> photo(
      CurrentDevice device, @PathVariable long id, @RequestParam String size) {
    var requested =
        switch (size) {
          case "thumb" -> SightingPhotoStore.Size.THUMB;
          case "full" -> SightingPhotoStore.Size.FULL;
          default -> throw SightingError.SIZE.exception();
        };
    return ResponseEntity.ok()
        .contentType(MediaType.IMAGE_JPEG)
        .cacheControl(CacheControl.noStore())
        .body(
            sightings
                .owner(id)
                .filter(device.id()::equals)
                .flatMap(owner -> photos.load(id, requested))
                .orElseThrow(SightingError.NOT_FOUND::exception));
  }

  @PostMapping(value = "/api/sightings", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  Sighting.Item submit(
      CurrentDevice device,
      HttpServletResponse response,
      @RequestParam String typeId,
      @RequestPart MultipartFile photo,
      @RequestParam(required = false) String takenAt) {
    if (!types.contains(typeId)) throw SightingError.TYPE.exception();
    var now = clock.instant();
    var submission =
        new Sighting.Submission(
            device.id(), typeId, takenAt(takenAt, now), now.truncatedTo(ChronoUnit.MICROS));
    try (var slot = uploads.acquire(response)) {
      return save(submission, SightingPhoto.prepare(photo));
    }
  }

  private Sighting.Item save(Sighting.Submission submission, SightingPhoto photo) {
    for (int attempt = 0; ; attempt++) {
      try {
        return sightings.insert(submission, photo);
      } catch (DataIntegrityViolationException e) {
        if (!(e.getCause() instanceof ConstraintViolationException violation)
            || violation.getErrorCode() != 1062) throw e;
        String key = violation.getConstraintName();
        if ("sightings.sightings_device_type".equals(key))
          throw SightingError.DUPLICATE.exception();
        if (attempt != 0 || !"sightings.sightings_daily_number".equals(key)) throw e;
      }
    }
  }

  private static Instant takenAt(String value, Instant now) {
    if (value == null) return null;
    try {
      Instant taken = Instant.parse(value);
      if (taken.isBefore(Instant.parse("1000-01-01T00:00:00Z"))
          || taken.isAfter(now.plusSeconds(60))) throw SightingError.TAKEN_AT.exception();
      return (taken.isAfter(now) ? now : taken).truncatedTo(ChronoUnit.MICROS);
    } catch (DateTimeParseException e) {
      throw SightingError.TAKEN_AT.exception();
    }
  }
}
