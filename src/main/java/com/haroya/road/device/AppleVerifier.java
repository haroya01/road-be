package com.haroya.road.device;

import static com.haroya.road.device.AppleClient.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.haroya.road.common.ApiException;
import java.math.BigInteger;
import java.security.*;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

@Component
final class AppleVerifier {
  private static final Base64.Decoder URL = Base64.getUrlDecoder();
  private final Clock clock;
  private final AppleSecrets secrets;
  private final AppleClient client;
  private final Semaphore waiters = new Semaphore(6);
  private final ReentrantLock loading = new ReentrantLock();
  private volatile Keys cache = new Keys(Map.of(), 0);
  private final AppleLimit logins = new AppleLimit(60);
  private long lastMiss = Long.MIN_VALUE;
  private String missing;

  private record Keys(Map<String, PublicKey> keys, long until) {}

  static final class Grant {
    final byte[] subject;
    final byte[] ciphertext;
    final long authorizedAt;
    final AppleReceipt receipt;

    Grant(byte[] subject, byte[] ciphertext, long authorizedAt, AppleReceipt receipt) {
      this.receipt = receipt;
      this.subject = subject;
      this.ciphertext = ciphertext;
      this.authorizedAt = authorizedAt;
    }
  }

  static final class Change {
    final byte[] subject;
    final String type;
    final long time;
    final byte[] eventHash;

    Change(byte[] subject, String type, long time, byte[] eventHash) {
      this.subject = subject;
      this.type = type;
      this.time = time;
      this.eventHash = eventHash;
    }
  }

  AppleVerifier(Clock clock, AppleSecrets secrets, AppleClient client) {
    this.clock = clock;
    this.secrets = secrets;
    this.client = client;
  }

  Grant login(String identityToken, String code, String nonce) {
    if (!valid(nonce, 256) || !valid(code, 2048)) throw ApiException.unauthorized();
    String digest = HexFormat.of().formatHex(DeviceHashes.digest(nonce));
    var identity = identity(identityToken);
    if (!digest.equals(text(identity, "nonce"))) throw ApiException.unauthorized();
    long authorizedAt = issuedAt(identity);
    logins.check(clock.instant());
    String subject = text(identity, "sub");
    byte[] ciphertext =
        client.exchange(code).map(result -> refresh(result, subject, digest)).orElse(null);
    return new Grant(
        secrets.subject(subject),
        ciphertext,
        authorizedAt,
        new AppleReceipt(DeviceHashes.digest("nonce:" + digest), time(identity, "exp")));
  }

  private byte[] refresh(JsonNode result, String subject, String digest) {
    if (!result.path("id_token").isString()) return null;
    var exchanged = identity(text(result, "id_token"));
    if (!subject.equals(text(exchanged, "sub"))
        || (exchanged.has("nonce") && !digest.equals(text(exchanged, "nonce"))))
      throw ApiException.unauthorized();
    if (!result.path("refresh_token").isString()) return null;
    String refresh = text(result, "refresh_token");
    return valid(refresh, 4096) ? secrets.seal(refresh) : null;
  }

  private long issuedAt(JsonNode claims) {
    long time = time(claims, "iat");
    if (time > clock.instant().getEpochSecond() + 60) throw ApiException.unauthorized();
    return time;
  }

  private JsonNode identity(String jwt) {
    var claims = verify(jwt);
    if (time(claims, "exp") <= clock.instant().getEpochSecond() || !valid(text(claims, "sub"), 255))
      throw ApiException.unauthorized();
    return claims;
  }

  Change notification(String jwt) {
    var claims = verify(jwt);
    issuedAt(claims);
    JsonNode event = claims.path("events");
    if (event.isString()) {
      try {
        event = JSON.readTree(event.asString());
      } catch (JacksonException invalid) {
        throw ApiException.unauthorized();
      }
    }
    long at = time(event, "event_time");
    if (at >= 1000000000000L) at /= 1000;
    if (at > clock.instant().getEpochSecond() + 60 || !valid(text(event, "sub"), 255))
      throw ApiException.unauthorized();
    return new Change(
        secrets.subject(text(event, "sub")),
        text(event, "type"),
        at,
        DeviceHashes.digest("event:" + text(claims, "jti")));
  }

  private static boolean valid(String value, int max) {
    return value != null && !value.isBlank() && value.length() <= max;
  }

  private static String text(JsonNode node, String key) {
    var value = node.path(key);
    if (!value.isString()) throw ApiException.unauthorized();
    return value.asString();
  }

  private static long time(JsonNode node, String key) {
    var value = node.path(key);
    if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() <= 0)
      throw ApiException.unauthorized();
    return value.asLong();
  }

  private JsonNode verify(String token) {
    if (!valid(token, 16384)) throw ApiException.unauthorized();
    String[] parts = token.split("[.]", -1);
    if (parts.length != 3) throw ApiException.unauthorized();
    try {
      var header = JSON.readTree(URL.decode(parts[0]));
      String kid = text(header, "kid");
      if (!valid(kid, 128)
          || !"RS256".equals(text(header, "alg"))
          || header.has("crit")
          || header.has("b64")) throw ApiException.unauthorized();
      var claims = JSON.readTree(URL.decode(parts[1]));
      if (!AppleSecrets.ISSUER.equals(text(claims, "iss"))
          || !secrets.bundle.equals(text(claims, "aud"))) throw ApiException.unauthorized();
      byte[] signed = URL.decode(parts[2]);
      if (signed.length < 256) throw ApiException.unauthorized();
      var signature = Signature.getInstance("SHA256withRSA");
      signature.initVerify(key(kid));
      signature.update((parts[0] + "." + parts[1]).getBytes(UTF_8));
      if (!signature.verify(signed)) throw ApiException.unauthorized();
      return claims;
    } catch (GeneralSecurityException | IllegalArgumentException | JacksonException failure) {
      throw ApiException.unauthorized();
    }
  }

  private PublicKey key(String kid) {
    long now = clock.instant().getEpochSecond();
    var snapshot = cache;
    PublicKey key = snapshot.keys.get(kid);
    if (snapshot.until > now && key != null) return key;
    if (!waiters.tryAcquire()) throw AppleClient.unavailable();
    try {
      if (!loading.tryLock(2, TimeUnit.SECONDS)) throw AppleClient.unavailable();
      try {
        if (cache.equals(snapshot)) {
          long start = clock.millis();
          if (start >= lastMiss && start < lastMiss + 1000) {
            if (kid.equals(missing)) throw ApiException.unauthorized();
            throw AppleClient.unavailable();
          }
          lastMiss = start;
          missing = null;
          cache = new Keys(fetch(), now + 3600);
          if (cache.keys.containsKey(kid)) lastMiss = Long.MIN_VALUE;
          else missing = kid;
        }
        key = cache.keys.get(kid);
        if (key == null) throw ApiException.unauthorized();
        return key;
      } finally {
        loading.unlock();
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw AppleClient.unavailable();
    } finally {
      waiters.release();
    }
  }

  private Map<String, PublicKey> fetch() {
    var result = new HashMap<String, PublicKey>();
    JsonNode keys = client.keys().path("keys");
    try {
      var factory = KeyFactory.getInstance("RSA");
      for (var jwk : keys) {
        if (!"RSA".equals(jwk.path("kty").asString(""))
            || !"RS256".equals(jwk.path("alg").asString(""))
            || !"sig".equals(jwk.path("use").asString(""))) continue;
        var spec =
            new RSAPublicKeySpec(
                new BigInteger(1, URL.decode(jwk.path("n").asString(""))),
                new BigInteger(1, URL.decode(jwk.path("e").asString(""))));
        result.put(jwk.path("kid").asString(""), factory.generatePublic(spec));
      }
      if (result.isEmpty()) throw AppleClient.unavailable();
      return Map.copyOf(result);
    } catch (GeneralSecurityException | IllegalArgumentException failure) {
      throw AppleClient.unavailable();
    }
  }
}
