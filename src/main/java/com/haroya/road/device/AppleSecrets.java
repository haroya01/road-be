package com.haroya.road.device;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.nio.ByteBuffer;
import java.security.*;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
final class AppleSecrets {
  static final String ISSUER = "https://appleid.apple.com";
  private final SecureRandom random = new SecureRandom();
  final String base;
  final String bundle;
  private final SecretKeySpec encryption;
  private final SecretKeySpec pepper;

  AppleSecrets(Environment env) {
    boolean production = env.matchesProfiles("prod", "production");
    base = production ? ISSUER : env.getProperty("APPLE_BASE_URL", "");
    bundle = env.getProperty("APPLE_BUNDLE_ID", "");
    if (!base.isEmpty()
        && ((!ISSUER.equals(base) && !base.matches("http://(127[.]0[.]0[.]1|localhost):[0-9]{1,5}"))
            || !bundle.matches("[A-Za-z0-9-]+([.][A-Za-z0-9-]+)*")))
      throw new IllegalStateException("Invalid Apple configuration");
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(
          new SecretKeySpec(env.getRequiredProperty("MARK_PEPPER").getBytes(UTF_8), "HmacSHA256"));
      encryption = new SecretKeySpec(mac.doFinal("apple-refresh-v1".getBytes(UTF_8)), "AES");
      pepper = new SecretKeySpec(mac.doFinal("apple-sub-v1".getBytes(UTF_8)), "HmacSHA256");
    } catch (GeneralSecurityException unavailable) {
      throw new IllegalStateException("Invalid Apple configuration");
    }
  }

  byte[] subject(String sub) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(pepper);
      return mac.doFinal(sub.getBytes(UTF_8));
    } catch (GeneralSecurityException e) {
      throw AppleClient.unavailable();
    }
  }

  byte[] seal(String token) {
    try {
      byte[] iv = new byte[12];
      random.nextBytes(iv);
      var cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, encryption, new GCMParameterSpec(128, iv));
      byte[] data = cipher.doFinal(token.getBytes(UTF_8));
      return ByteBuffer.allocate(iv.length + data.length).put(iv).put(data).array();
    } catch (GeneralSecurityException e) {
      throw AppleClient.unavailable();
    }
  }

  String open(byte[] data) {
    try {
      var cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, encryption, new GCMParameterSpec(128, data, 0, 12));
      return new String(cipher.doFinal(data, 12, data.length - 12), UTF_8);
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      throw AppleClient.unavailable();
    }
  }
}
