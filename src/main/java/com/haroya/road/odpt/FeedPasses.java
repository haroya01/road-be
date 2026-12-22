package com.haroya.road.odpt;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
final class FeedPasses {
  static final Duration LIFE = Duration.ofHours(24);
  private static final String ALGORITHM = "HmacSHA256";
  private static final int EXPIRY = Long.BYTES, SIGNATURE = 32;
  private final SecretKeySpec key;
  private final Clock clock;

  FeedPasses(Environment env, Clock clock) {
    this.clock = clock;
    var root = new SecretKeySpec(env.getRequiredProperty("MARK_PEPPER").getBytes(UTF_8), ALGORITHM);
    key = new SecretKeySpec(sign(root, "feed-pass-v1".getBytes(UTF_8)), ALGORITHM);
  }

  record Issued(String pass, Instant expiresAt) {}

  Issued issue() {
    var expires = clock.instant().truncatedTo(ChronoUnit.HOURS).plus(LIFE);
    byte[] expiry = ByteBuffer.allocate(EXPIRY).putLong(expires.getEpochSecond()).array();
    byte[] pass =
        ByteBuffer.allocate(EXPIRY + SIGNATURE).put(expiry).put(sign(key, expiry)).array();
    return new Issued(Base64.getUrlEncoder().withoutPadding().encodeToString(pass), expires);
  }

  boolean valid(@Nullable String pass) {
    if (pass == null) return false;
    byte[] raw;
    try {
      raw = Base64.getUrlDecoder().decode(pass);
    } catch (IllegalArgumentException unreadable) {
      return false;
    }
    if (raw.length != EXPIRY + SIGNATURE) return false;
    var buffer = ByteBuffer.wrap(raw);
    byte[] expiry = new byte[EXPIRY], signature = new byte[SIGNATURE];
    buffer.get(expiry).get(signature);
    return MessageDigest.isEqual(signature, sign(key, expiry))
        && clock.instant().getEpochSecond() < ByteBuffer.wrap(expiry).getLong();
  }

  private static byte[] sign(SecretKeySpec key, byte[] value) {
    try {
      var mac = Mac.getInstance(ALGORITHM);
      mac.init(key);
      return mac.doFinal(value);
    } catch (GeneralSecurityException unavailable) {
      throw new IllegalStateException(unavailable);
    }
  }
}
