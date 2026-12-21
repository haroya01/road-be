package com.haroya.road.device;

import com.haroya.road.common.ApiException;
import java.text.Normalizer;
import java.util.Locale;

record Nickname(String value) {
  private static final int MAX_LENGTH = 12;

  Nickname {
    if (value == null) {
      value = "";
    }
    StringBuilder cleaned = new StringBuilder();
    value
        .codePoints()
        .forEach(
            c -> {
              if (Character.isISOControl(c)) {
                throw ApiException.badRequest("nickname_control");
              }
              if (Character.getType(c) == Character.SURROGATE) {
                throw ApiException.badRequest("body_unreadable");
              }
              if (Character.getType(c) != Character.FORMAT) {
                cleaned.appendCodePoint(c);
              }
            });
    value = Normalizer.normalize(cleaned, Normalizer.Form.NFC).strip();
    int length = value.codePointCount(0, value.length());
    if (length == 0 || length > MAX_LENGTH) {
      throw ApiException.badRequest("nickname_length").with("max", MAX_LENGTH);
    }
  }

  String key() {
    return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
  }
}
