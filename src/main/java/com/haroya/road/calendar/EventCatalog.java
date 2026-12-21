package com.haroya.road.calendar;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

@Component
final class EventCatalog {
  record Version(String json, String etag) {}

  private volatile Version current;

  EventCatalog(@Value("classpath:calendar/events.json") Resource resource) throws IOException {
    var bytes = ByteBuffer.wrap(resource.getContentAsByteArray());
    replace(UTF_8.newDecoder().decode(bytes).toString());
  }

  Version current() {
    return current;
  }

  void replace(String json) {
    EventChanges.validate(json);
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(json.getBytes(UTF_8));
      current = new Version(json, "\"" + HexFormat.of().formatHex(digest) + "\"");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
