package com.haroya.road.timetable;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.FileSystemUtils;

@IntegrationTest
class TimetableApiTest {
  private static final String MANIFEST =
      """
      {"schema":1,"version":"0a1B2c","sha256":"00","bytes":9,"sources":[{"operator":"都営"}]}""";
  @TempDir static Path base;
  @LocalServerPort int port;
  @Autowired QueryContracts contracts;

  @DynamicPropertySource
  static void directory(DynamicPropertyRegistry registry) {
    registry.add("road.timetable.directory", () -> base.resolve("timetables").toString());
  }

  @AfterEach
  void clear() throws IOException {
    FileSystemUtils.deleteRecursively(base.resolve("timetables"));
  }

  @Test
  void answersNotFoundBeforeTheFirstFile() throws Exception {
    missing(contracts.capture("timetable-missing", () -> get("")).value());
    missing(get("/0a1B2c"));
    Files.createDirectory(base.resolve("timetables"));
    missing(get(""));
  }

  @Test
  void servesTheManifestAndThePackedFileAsWritten() throws Exception {
    byte[] packed = publish("0a1B2c", "SQLite 都営");

    var manifest = contracts.capture("timetable-current", () -> get("")).value();
    assertThat(manifest.statusCode()).isEqualTo(200);
    assertThat(header(manifest, "Content-Type")).isEqualTo("application/json");
    assertThat(header(manifest, "Cache-Control")).isEqualTo("no-cache");
    assertThat(manifest.body()).isEqualTo(MANIFEST.getBytes(UTF_8));

    var file = contracts.capture("timetable-file", () -> get("/0a1B2c")).value();
    assertThat(file.statusCode()).isEqualTo(200);
    assertThat(header(file, "Content-Encoding")).isEqualTo("gzip");
    assertThat(header(file, "Content-Type")).isEqualTo("application/vnd.sqlite3");
    assertThat(header(file, "Content-Length")).isEqualTo(String.valueOf(packed.length));
    assertThat(header(file, "Cache-Control")).isEqualTo("max-age=31536000, public, immutable");
    assertThat(file.body()).isEqualTo(packed);
    try (var unpacked = new GZIPInputStream(new ByteArrayInputStream(file.body()))) {
      assertThat(unpacked.readAllBytes()).isEqualTo("SQLite 都営".getBytes(UTF_8));
    }
  }

  @Test
  void aSignedRequestKeepsTheAnswersOwnCacheRule() throws Exception {
    publish("0a1B2c", "SQLite");
    assertThat(header(get("/0a1B2c", "Authorization", "Bearer unknown"), "Cache-Control"))
        .isEqualTo("max-age=31536000, public, immutable");
  }

  @Test
  void readsANewVersionWithoutARestart() throws Exception {
    publish("0a1B2c", "old");
    assertThat(get("").body()).isEqualTo(MANIFEST.getBytes(UTF_8));
    publish("ffff", "new");
    assertThat(new String(get("").body(), UTF_8)).contains("\"version\":\"ffff\"");
    assertThat(get("/ffff").statusCode()).isEqualTo(200);
    assertThat(get("/0a1B2c").statusCode()).isEqualTo(200);
  }

  @Test
  void refusesAnythingThatIsNotAVersion() throws Exception {
    publish("0a1B2c", "SQLite");
    Files.writeString(base.resolve("secret.sqlite.gz"), "secret");
    Files.writeString(base.resolve("timetables/a-b.sqlite.gz"), "raw");
    for (String path :
        new String[] {
          "/ffff",
          "/a-b",
          "/current.json",
          "/0a1B2c.sqlite.gz",
          "/..",
          "/%2e%2e",
          "/%2e%2e%2fsecret",
          "/..%2fsecret",
          "/%00",
          "/" + "a".repeat(65)
        }) {
      var response = get(path);
      assertThat(response.statusCode()).as(path).isIn(400, 404);
      assertThat(new String(response.body(), UTF_8)).as(path).doesNotContain("secret", "raw");
    }
    missing(get("/ffff"));
    missing(get("/a-b"));
  }

  private byte[] publish(String version, String content) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var gzip = new GZIPOutputStream(bytes)) {
      gzip.write(content.getBytes(UTF_8));
    }
    var directory = Files.createDirectories(base.resolve("timetables"));
    Files.write(directory.resolve(version + ".sqlite.gz"), bytes.toByteArray());
    Files.writeString(directory.resolve("current.json"), MANIFEST.replace("0a1B2c", version));
    return bytes.toByteArray();
  }

  private void missing(HttpResponse<byte[]> response) {
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(new String(response.body(), UTF_8)).isEqualTo("{\"error\":\"not_found\"}");
    assertThat(response.headers().firstValue("Content-Encoding")).isEmpty();
  }

  private HttpResponse<byte[]> get(String path) throws Exception {
    return get(path, "Accept", "*/*");
  }

  private HttpResponse<byte[]> get(String path, String... headers) throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      return client.send(
          HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/timetables" + path))
              .headers(headers)
              .build(),
          HttpResponse.BodyHandlers.ofByteArray());
    }
  }

  private static String header(HttpResponse<?> response, String name) {
    return response.headers().firstValue(name).orElse(null);
  }
}
