package com.haroya.road.note;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;

record CardCursor(LocalDateTime publishAt, long id) {
  String encode() {
    var bytes =
        ByteBuffer.allocate(2 * Long.BYTES)
            .putLong(publishAt.toInstant(ZoneOffset.UTC).toEpochMilli())
            .putLong(id)
            .array();
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  static CardCursor decode(String value) {
    if (value == null) return null;
    if (value.length() != 22) throw CardError.INVALID.exception();
    try {
      var bytes = ByteBuffer.wrap(Base64.getUrlDecoder().decode(value));
      if (bytes.remaining() != 2 * Long.BYTES) throw CardError.INVALID.exception();
      var time = LocalDateTime.ofInstant(Instant.ofEpochMilli(bytes.getLong()), ZoneOffset.UTC);
      var cursor = new CardCursor(time, bytes.getLong());
      if (time.getYear() < 1000
          || time.getYear() > 9999
          || cursor.id <= 0
          || !cursor.encode().equals(value)) throw CardError.INVALID.exception();
      return cursor;
    } catch (IllegalArgumentException e) {
      throw CardError.INVALID.exception();
    }
  }
}
