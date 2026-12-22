package com.haroya.road.admin;

import com.haroya.road.common.web.RequestHealth;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnBooleanProperty("road.admin.enabled")
class ServerState {
  private static final Pattern MEMORY =
      Pattern.compile("(?m)^(MemTotal|MemAvailable): +([0-9]+) kB$");
  private final RequestHealth requests;
  private final Path memory;
  private final Path status;

  ServerState(
      RequestHealth requests,
      @Value("${road.admin.memory-file:/proc/meminfo}") Path memory,
      @Value("${road.admin.status-dir:/var/lib/road-status}") Path status) {
    this.requests = requests;
    this.memory = memory;
    this.status = status;
  }

  record Usage(long usedMb, long totalMb) {
    public int percent() {
      return totalMb == 0 ? 0 : (int) (usedMb * 100 / totalMb);
    }
  }

  record Snapshot(
      @Nullable Usage memory,
      @Nullable Usage disk,
      Duration uptime,
      RequestHealth.Counts hour,
      RequestHealth.Counts day,
      @Nullable Instant backup) {}

  Snapshot read() {
    return new Snapshot(
        memory(),
        disk(),
        Duration.ofMillis(ManagementFactory.getRuntimeMXBean().getUptime()),
        requests.last(1),
        requests.last(24),
        backup());
  }

  private @Nullable Usage memory() {
    try {
      long total = 0, available = 0;
      var found = MEMORY.matcher(Files.readString(memory));
      while (found.find()) {
        long mb = Long.parseLong(found.group(2)) / 1024;
        if (found.group(1).equals("MemTotal")) total = mb;
        else available = mb;
      }
      return total == 0 ? null : new Usage(total - available, total);
    } catch (IOException e) {
      return null;
    }
  }

  private @Nullable Usage disk() {
    try {
      var store = Files.getFileStore(status);
      long total = store.getTotalSpace() >> 20;
      return new Usage(total - (store.getUsableSpace() >> 20), total);
    } catch (IOException e) {
      return null;
    }
  }

  private @Nullable Instant backup() {
    try {
      return Files.getLastModifiedTime(status.resolve("backup")).toInstant();
    } catch (IOException e) {
      return null;
    }
  }
}
