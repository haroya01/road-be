package com.haroya.road.support;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.encoder.Encoder;
import ch.qos.logback.core.encoder.EncoderBase;
import com.haroya.road.common.logging.EncodedEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class RequestOutput extends EncoderBase<ILoggingEvent> implements AutoCloseable {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final List<String> lines = new ArrayList<>();
  private final ConsoleAppender<ILoggingEvent> console =
      (ConsoleAppender<ILoggingEvent>)
          ((Logger) LoggerFactory.getLogger("road.events")).getAppender("CONSOLE");
  private final Encoder<ILoggingEvent> original = console.getEncoder();
  private boolean overflow;

  public RequestOutput() {
    console.setEncoder(this);
  }

  @Override
  public synchronized byte[] encode(ILoggingEvent event) {
    var bytes = original.encode(event);
    if (bytes.length > 8192 || lines.size() == 64) overflow = true;
    else lines.add(new String(bytes, UTF_8));
    notifyAll();
    return bytes;
  }

  @Override
  public byte[] headerBytes() {
    return original.headerBytes();
  }

  @Override
  public byte[] footerBytes() {
    return original.footerBytes();
  }

  public synchronized JsonNode find(List<String> headers, int status) throws InterruptedException {
    assertThat(headers)
        .singleElement()
        .asString()
        .matches("r_[0-9a-f]{12}4[0-9a-f]{3}[89ab][0-9a-f]{15}");
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (true) {
      assertThat(overflow).isFalse();
      var matches = lines.stream().filter(line -> line.contains(headers.getFirst())).toList();
      if (!matches.isEmpty()) {
        assertThat(matches).hasSize(1);
        var event = JSON.readTree(matches.getFirst());
        assertThat(EncodedEvent.valid(event)).isTrue();
        assertThat(event.get("event").asString()).isEqualTo("http.request");
        assertThat(event.get("request_id").asString()).isEqualTo(headers.getFirst());
        assertThat(event.get("status").asInt()).isEqualTo(status);
        assertThat(event.has("sql_unknown")).isFalse();
        assertThat(event.get("duration_ms").asLong()).isNotNegative();
        return event;
      }
      long remaining = end - System.nanoTime();
      if (remaining <= 0) throw new AssertionError("Missing encoded request completion");
      TimeUnit.NANOSECONDS.timedWait(this, remaining);
    }
  }

  public synchronized void excludes(String value) {
    assertThat(lines.stream().noneMatch(line -> line.contains(value))).isTrue();
  }

  @Override
  public synchronized void close() {
    console.setEncoder(original);
    assertThat(overflow).isFalse();
    assertThat(
            lines.stream()
                .map(JSON::readTree)
                .filter(e -> e.has("request_id"))
                .map(e -> e.get("request_id").asString())
                .toList())
        .doesNotHaveDuplicates();
  }
}
