package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.*;

import com.haroya.road.support.TestClock;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StationInputTest {
  @TempDir Path dir;
  final TestClock time = new TestClock();
  final String key = OdptRelayTest.randomKey();
  final List<URI> calls = new ArrayList<>();
  String location = "https://files.odpt.org/data?signature=x";
  byte[] bytes = {91, 93};
  long length = 2;
  int status = 200;
  String condition;
  final StationInput input =
      new StationInput(time, StationInfoController.END, "store.example.org", this::connection);

  StationInputTest() {
    time.set(Instant.EPOCH);
  }

  HttpURLConnection connection(URI uri) throws IOException {
    calls.add(uri);
    boolean redirect = uri.getPath().startsWith("/api/");
    return new HttpURLConnection(uri.toURL()) {
      public void connect() {}

      public boolean usingProxy() {
        return false;
      }

      public void disconnect() {}

      public int getResponseCode() {
        assertThat(getInstanceFollowRedirects()).isFalse();
        condition = getRequestProperty("If-None-Match");
        return redirect ? 302 : status;
      }

      public String getHeaderField(String name) {
        return name.equals("Location") ? location : "\"abc\"";
      }

      public long getContentLengthLong() {
        return length;
      }

      public java.io.InputStream getInputStream() {
        if (status != 200) throw new AssertionError();
        return new ByteArrayInputStream(bytes);
      }
    };
  }

  @Test
  void redirectedDownloadAndCache() throws Exception {
    Path file = input.download(dir, true, "Station", key).file();
    assertThat(Files.readString(file)).isEqualTo("[]");
    assertThat(calls).hasSize(2);
    assertThat(calls.getFirst().getHost()).isEqualTo("api-challenge.odpt.org");
    assertThat(calls.getFirst().getPath()).isEqualTo("/api/v4/odpt:Station.json");
    assertThat(calls.getLast().toString()).isEqualTo(location);
    assertThat(Files.readString(dir.resolve("Station.etag"))).doesNotContain(key);
    status = 304;
    input.download(dir, true, "Station", key);
    assertThat(condition).isEqualTo("\"abc\"");
    assertThat(calls).hasSize(4);
    time.set(StationInfoController.END);
    assertThatThrownBy(() -> input.download(dir, true, "Station", key))
        .isInstanceOf(IllegalStateException.class);
    location = "https://store.example.org/a";
    status = 200;
    input.download(dir, false, "PassengerSurvey", key);
    assertThat(calls.get(4).getHost()).isEqualTo("api.odpt.org");
    assertThat(calls.getLast().toString()).isEqualTo(location);
  }

  @ParameterizedTest
  @ValueSource(ints = {200, 304})
  void fetchedWhenTheProviderLastConfirmedTheFile(int unchanged) throws Exception {
    var received = Instant.parse("2026-12-15T19:00:05Z");
    time.set(received.plusMillis(700));
    assertThat(input.download(dir, true, "Station", key).fetched()).isEqualTo(received);
    assertThat(input.stored(dir, "Station").fetched()).isEqualTo(received);
    var confirmed = Instant.parse("2026-12-22T19:00:05Z");
    time.set(confirmed);
    status = unchanged;
    bytes = new byte[0];
    assertThat(input.download(dir, true, "Station", key).fetched()).isEqualTo(confirmed);
    assertThat(condition).isEqualTo("\"abc\"");
    time.set(confirmed.plusSeconds(60));
    assertThat(input.stored(dir, "Station").fetched()).isEqualTo(confirmed);
    status = 503;
    assertThatThrownBy(() -> input.download(dir, true, "Station", key))
        .isInstanceOf(IOException.class);
    assertThat(input.stored(dir, "Station").fetched()).isEqualTo(confirmed);
  }

  @Test
  void storedFileWithoutItsOwnReceiptHasNoFetchTime() throws Exception {
    Path file = Files.writeString(dir.resolve("Station.json"), "[]");
    assertThat(input.stored(dir, "Station")).isEqualTo(new StationInput.Download(file, null));
    Path receipt = dir.resolve("Station.etag");
    for (String other :
        List.of("\"abc\"\n2", "\"abc\"\n2\n2026-12", "\"abc\"\n3\n2026-12-22T19:00:05Z")) {
      Files.writeString(receipt, other);
      assertThat(input.stored(dir, "Station").fetched()).isNull();
    }
    Files.writeString(receipt, "\"abc\"\n2");
    status = 304;
    var confirmed = Instant.parse("2026-12-22T19:00:05Z");
    time.set(confirmed);
    assertThat(input.download(dir, true, "Station", key).fetched()).isEqualTo(confirmed);
    assertThat(input.stored(dir, "Station").fetched()).isEqualTo(confirmed);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://store.example.org/data",
        "https://files.odpt.org.evil.example/x",
        "https://badodpt.org/x",
        "https://user@files.odpt.org/x",
        "https://store.example.org:8443/",
        "https://files.odpt.org/data?acl:consumerKey=",
        "broken"
      })
  void refusesUntrustedRedirects(String value) {
    location = value;
    assertThatThrownBy(() -> input.download(dir, true, "Station", key))
        .isInstanceOf(IOException.class)
        .hasNoCause()
        .hasMessageNotContaining(key);
    assertThat(calls).hasSize(1);
  }

  @Test
  void lengthMismatchAndUnsupportedPathNeverPublish() throws IOException {
    assertThatThrownBy(() -> input.download(dir, false, "Station?query", key))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(calls).isEmpty();
    length = 3;
    assertThatThrownBy(() -> input.download(dir, false, "StationTimetable", key))
        .isInstanceOf(IOException.class);
    assertThat(dir.resolve("StationTimetable.json")).doesNotExist();
    location = "https://files.odpt.org/" + key;
    assertThatThrownBy(() -> input.download(dir, false, "Station", key))
        .isInstanceOf(IOException.class)
        .hasMessageNotContaining(key);
    assertThat(calls).hasSize(3);
  }

  @Test
  void credentialInBodyIsNeverCached() {
    bytes = (" ".repeat(65530) + key).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    length = bytes.length;
    assertThatThrownBy(() -> input.download(dir, true, "Station", key))
        .isInstanceOf(IOException.class)
        .hasNoCause()
        .hasMessageNotContaining(key);
    assertThat(dir.resolve("Station.json")).doesNotExist();
    assertThat(dir.resolve("Station.part")).doesNotExist();
  }

  @Test
  void transportFailureDoesNotEchoRequest() {
    var source =
        new StationInput(
            time,
            StationInfoController.END,
            "",
            uri -> {
              throw new IOException(uri.toString());
            });
    assertThatThrownBy(() -> source.download(dir, true, "Station", key))
        .isInstanceOf(IOException.class)
        .hasNoCause()
        .hasMessageNotContaining(key);
  }
}
