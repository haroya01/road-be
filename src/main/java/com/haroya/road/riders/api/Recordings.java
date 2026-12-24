package com.haroya.road.riders.api;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

public interface Recordings {
  record Recording(String name, long bytes, Instant storedAt, @Nullable Instant handledAt) {
    public boolean report() {
      return name.endsWith(".report");
    }
  }

  record Inbox(List<Recording> pending, int more, List<Recording> handled) {
    public long bytes() {
      return pending.stream().mapToLong(Recording::bytes).sum();
    }
  }

  Inbox inbox();

  Optional<URI> download(String name);

  void zip(List<Recording> recordings, OutputStream out) throws IOException;

  int handle(List<String> names);

  int reopen(List<String> names);
}
