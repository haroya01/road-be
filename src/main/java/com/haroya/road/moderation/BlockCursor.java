package com.haroya.road.moderation;

import java.nio.ByteBuffer;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;

record BlockCursor(LocalDateTime createdAt, UUID blocked) {
  private static final LocalDateTime EPOCH = LocalDateTime.of(1970, 1, 1, 0, 0);

  String encode() {
    byte[] data =
        ByteBuffer.allocate(3 * Long.BYTES)
            .putLong(ChronoUnit.MICROS.between(EPOCH, createdAt))
            .putLong(blocked.getMostSignificantBits())
            .putLong(blocked.getLeastSignificantBits())
            .array();
    return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
  }

  static BlockCursor decode(String value) {
    if (value.length() != 32) throw ModerationError.BLOCK_PAGE.badRequest();
    byte[] data;
    try {
      data = Base64.getUrlDecoder().decode(value);
    } catch (IllegalArgumentException e) {
      throw ModerationError.BLOCK_PAGE.badRequest();
    }
    if (data.length != 3 * Long.BYTES) throw ModerationError.BLOCK_PAGE.badRequest();
    var buffer = ByteBuffer.wrap(data);
    var time = EPOCH.plus(buffer.getLong(), ChronoUnit.MICROS);
    if (time.getYear() < 1000 || time.getYear() > 9999)
      throw ModerationError.BLOCK_PAGE.badRequest();
    return new BlockCursor(time, new UUID(buffer.getLong(), buffer.getLong()));
  }
}
