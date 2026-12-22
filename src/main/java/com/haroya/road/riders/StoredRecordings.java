package com.haroya.road.riders;

import com.haroya.road.riders.api.Recordings;
import com.haroya.road.storage.api.PhotoObjects;
import java.net.URI;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
class StoredRecordings implements Recordings {
  static final String PREFIX = "recordings/";
  private static final Duration LIFETIME = Duration.ofMinutes(5);
  private final PhotoObjects objects;

  StoredRecordings(PhotoObjects objects) {
    this.objects = objects;
  }

  @Override
  public List<Recording> recent() {
    return objects.list(PREFIX).stream()
        .map(o -> new Recording(o.key().substring(PREFIX.length()), o.bytes(), o.storedAt()))
        .sorted(Comparator.comparing(Recording::storedAt).reversed())
        .limit(200)
        .toList();
  }

  @Override
  public Optional<URI> download(String name) {
    if (!name.matches("[0-9]{8}-[0-9]{6}-[a-f0-9-]{36}[.](field|report)")) return Optional.empty();
    return Optional.of(objects.presign(PREFIX + name, LIFETIME));
  }
}
