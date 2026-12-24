package com.haroya.road.riders;

import com.haroya.road.riders.api.Recordings;
import com.haroya.road.storage.api.PhotoObjects;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.stereotype.Component;

@Component
class StoredRecordings implements Recordings {
  static final String PREFIX = "recordings/";
  private static final String NAME = "[0-9]{8}-[0-9]{6}-[a-f0-9-]{36}[.](field|report)";
  private static final Duration LIFETIME = Duration.ofMinutes(5);
  private static final int SHOWN = 200;
  private final PhotoObjects objects;
  private final HandledRecordings handled;

  StoredRecordings(PhotoObjects objects, HandledRecordings handled) {
    this.objects = objects;
    this.handled = handled;
  }

  @Override
  public Inbox inbox() {
    var times = handled.times();
    var all =
        objects.list(PREFIX).stream()
            .map(
                o -> {
                  String name = o.key().substring(PREFIX.length());
                  return new Recording(name, o.bytes(), o.storedAt(), times.get(name));
                })
            .filter(r -> r.name().matches(NAME))
            .sorted(Comparator.comparing(Recording::storedAt).reversed())
            .toList();
    var pending = all.stream().filter(r -> r.handledAt() == null).toList();
    var done = all.stream().filter(r -> r.handledAt() != null).limit(SHOWN).toList();
    return new Inbox(
        pending.stream().limit(SHOWN).toList(), Math.max(0, pending.size() - SHOWN), done);
  }

  @Override
  public Optional<URI> download(String name) {
    if (!name.matches(NAME)) return Optional.empty();
    return Optional.of(objects.presign(PREFIX + name, LIFETIME));
  }

  @Override
  public void zip(List<Recording> recordings, OutputStream out) throws IOException {
    var zip = new ZipOutputStream(out);
    for (var recording : recordings) {
      try (var file = objects.open(PREFIX + recording.name())) {
        var entry = new ZipEntry(recording.name());
        entry.setTime(recording.storedAt().toEpochMilli());
        zip.putNextEntry(entry);
        file.transferTo(zip);
        zip.closeEntry();
      }
    }
    zip.finish();
    zip.flush();
  }

  @Override
  public int handle(List<String> names) {
    return handled.add(checked(names));
  }

  @Override
  public int reopen(List<String> names) {
    return handled.remove(checked(names));
  }

  private static List<String> checked(List<String> names) {
    if (!names.stream().allMatch(n -> n.matches(NAME))) throw new IllegalArgumentException();
    return names.stream().distinct().toList();
  }
}
