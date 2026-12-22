package com.haroya.road.odpt;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class StationArchive {
  private final StationImport importer;
  private final OdptTokens tokens;
  private final StationInput input;
  private final ObjectMapper mapper;

  StationArchive(
      StationImport importer,
      OdptTokens tokens,
      ObjectMapper mapper,
      Clock clock,
      @Value("${road.station.storage-host:dataodpt.blob.core.windows.net}") String storageHost) {
    this.importer = importer;
    this.tokens = tokens;
    this.mapper = mapper;
    input =
        new StationInput(
            clock,
            importer.expiry(),
            storageHost,
            uri -> (HttpURLConnection) uri.toURL().openConnection());
  }

  void sync(Path directory, boolean offline) throws IOException {
    Files.createDirectories(directory);
    try (var channel =
            FileChannel.open(
                directory.resolve("import.lock"),
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE);
        var lock = channel.tryLock()) {
      if (lock == null) throw new IllegalStateException("Station import in progress");
      purge(directory);
      var operators = Operator.select(mapper, "", null);
      sync(directory.resolve("standard"), false, operators, offline);
      if (input.clock().instant().isBefore(input.end())) {
        try {
          sync(directory.resolve("challenge"), true, operators, offline);
        } finally {
          purge(directory);
        }
      }
    }
  }

  void purge(Path directory) throws IOException {
    if (input.clock().instant().isBefore(input.end())) return;
    importer.purge();
    var challenge = directory.resolve("challenge");
    if (!Files.isDirectory(challenge)) return;
    for (String kind : StationInput.KINDS) {
      for (String suffix : List.of(".json", ".etag", ".part"))
        Files.deleteIfExists(challenge.resolve(kind + suffix));
    }
    FileSystemUtils.deleteRecursively(challenge.resolve("split"));
    try (var files = Files.list(challenge)) {
      if (files.findAny().isEmpty()) Files.deleteIfExists(challenge);
    }
  }

  private void sync(Path dir, boolean challenge, List<Operator> catalog, boolean offline)
      throws IOException {
    var ids = catalog.stream().filter(op -> op.challenge() == challenge).map(Operator::id).toList();
    Files.createDirectories(dir);
    var temp = dir.resolve("split");
    FileSystemUtils.deleteRecursively(temp);
    var fetched = new HashMap<String, Instant>();
    try {
      for (String kind : StationInput.KINDS) {
        var download =
            offline
                ? input.stored(dir, kind)
                : input.download(dir, challenge, kind, tokens.stationKey(challenge));
        try {
          split(download.file(), temp, kind, ids);
        } catch (IOException | RuntimeException invalid) {
          Files.deleteIfExists(dir.resolve(kind + ".etag"));
          throw invalid;
        }
        fetched.put(kind, download.fetched());
      }
      for (String id : ids) importer.load(temp, id, fetched);
    } finally {
      FileSystemUtils.deleteRecursively(temp);
    }
  }

  private void split(Path file, Path temp, String kind, List<String> ids) throws IOException {
    try (var outputs = new Outputs();
        var stream = Files.newInputStream(file);
        var parser = mapper.createParser(stream)) {
      for (String id : ids)
        outputs.open(Files.createDirectories(temp.resolve(id)).resolve(kind + ".json"), id);
      var reader = mapper.reader().without(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
      if (parser.nextToken() != JsonToken.START_ARRAY) throw new IllegalArgumentException();
      int count = 0;
      while (parser.nextToken() != JsonToken.END_ARRAY) {
        if (parser.currentToken() != JsonToken.START_OBJECT) throw new IllegalArgumentException();
        JsonNode row = reader.readTree(parser);
        if (!("odpt:" + kind).equals(row.path("@type").asString("")))
          throw new IllegalArgumentException();
        count++;
        String operator = row.path("odpt:operator").asString("");
        var out = outputs.files.get(operator);
        if (out == null) continue;
        if (!outputs.written.add(operator)) out.write(',');
        out.write(mapper.writeValueAsBytes(row));
      }
      if (parser.nextToken() != null || count == 1000 || outputs.written.isEmpty())
        throw new IllegalArgumentException("Incomplete station archive");
      for (var out : outputs.files.values()) out.write(']');
    }
  }

  private static final class Outputs implements AutoCloseable {
    final Map<String, OutputStream> files = new HashMap<>();
    final Set<String> written = new HashSet<>();

    void open(Path path, String id) throws IOException {
      var out = new BufferedOutputStream(Files.newOutputStream(path));
      files.put("odpt.Operator:" + id, out);
      out.write('[');
    }

    @Override
    public void close() throws IOException {
      IOException error = null;
      for (var out : files.values()) {
        try {
          out.close();
        } catch (IOException failure) {
          error = failure;
        }
      }
      if (error != null) throw error;
    }
  }
}

@Component
class StationExpiry {
  static final String DIRECTORY = "${road.station.directory:${java.io.tmpdir}/road-stations}";
  private final StationArchive archive;
  private final StationImport importer;
  private final TaskScheduler scheduler;
  private final Path directory;

  StationExpiry(
      StationArchive archive,
      StationImport importer,
      TaskScheduler scheduler,
      @Value(DIRECTORY) String directory) {
    this.archive = archive;
    this.importer = importer;
    this.scheduler = scheduler;
    this.directory = Path.of(directory);
  }

  @EventListener(ApplicationReadyEvent.class)
  void start() {
    var unused =
        scheduler.scheduleWithFixedDelay(
            () -> {
              try {
                archive.purge(directory);
              } catch (IOException failure) {
                throw new java.io.UncheckedIOException(failure);
              }
            },
            importer.expiry(),
            Duration.ofHours(1));
  }
}
