package com.haroya.road.device;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

@Component
class DeviceHashes {
  private final String pepper;

  DeviceHashes(@Value("#{systemEnvironment['MARK_PEPPER']}") String pepper) {
    Assert.hasText(pepper, "MARK_PEPPER is required");
    this.pepper = pepper;
  }

  String mark(UUID id) {
    return HexFormat.of().formatHex(digest(pepper + ":" + id), 0, 8);
  }

  static byte[] tokenHash(UUID token) {
    return digest(token.toString());
  }

  private static byte[] digest(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
