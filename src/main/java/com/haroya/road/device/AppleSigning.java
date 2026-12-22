package com.haroya.road.device;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.haroya.road.device.api.AppleStatus.State;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.*;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
final class AppleSigning {
  private static final Base64.Encoder URL = Base64.getUrlEncoder().withoutPadding();
  private final String file;
  private final String configuredTeam;
  private final String configuredId;
  private final AppleSecrets secrets;
  private volatile String rejected;

  AppleSigning(Environment env, AppleSecrets secrets) {
    this.secrets = secrets;
    file = env.getProperty("APPLE_PRIVATE_KEY_FILE", "");
    configuredTeam = env.getProperty("APPLE_TEAM_ID", "");
    configuredId = env.getProperty("APPLE_KEY_ID", "");
  }

  static final class Key {
    private final String team;
    private final String id;
    private final PrivateKey signing;
    final String fingerprint;

    Key(String team, String id, String pem) throws GeneralSecurityException {
      this.team = team;
      this.id = id;
      fingerprint = HexFormat.of().formatHex(DeviceHashes.digest(team + ":" + id + ":" + pem));
      signing =
          KeyFactory.getInstance("EC")
              .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
      if (((ECPrivateKey) signing).getParams().getOrder().bitLength() != 256)
        throw new InvalidKeyException();
    }
  }

  private static String field(Path key, String name, String fallback) throws IOException {
    var path = key.resolveSibling(name);
    return Files.isRegularFile(path) ? read(path) : fallback;
  }

  private static String read(Path path) throws IOException {
    try (var stream = Files.newInputStream(path)) {
      var bytes = stream.readNBytes(8193);
      if (bytes.length > 8192) throw new IOException();
      return new String(bytes, UTF_8).strip();
    }
  }

  private Key load() throws IOException, GeneralSecurityException {
    if (file.isBlank() || Files.notExists(Path.of(file))) return null;
    Path path = Path.of(file).toRealPath();
    String team = field(path, "APPLE_TEAM_ID", configuredTeam);
    String id = field(path, "APPLE_KEY_ID", configuredId);
    if (team.isBlank() || id.isBlank()) return null;
    if (!team.matches("[A-Z0-9]{10}") || !id.matches("[A-Z0-9]{10}"))
      throw new InvalidKeyException();
    String pem =
        read(path)
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replaceAll("\\s", "");
    return new Key(team, id, pem);
  }

  State state() {
    try {
      var key = load();
      if (key == null) return State.MISSING;
      return key.fingerprint.equals(rejected) ? State.REJECTED : State.PRESENT;
    } catch (GeneralSecurityException | IOException | RuntimeException invalid) {
      return State.REJECTED;
    }
  }

  Key current() {
    try {
      return load();
    } catch (GeneralSecurityException | IOException | RuntimeException invalid) {
      return null;
    }
  }

  void result(Key key, boolean accepted) {
    if (!accepted) rejected = key.fingerprint;
    else if (key.fingerprint.equals(rejected)) rejected = null;
  }

  String clientSecret(Key key, long now) throws GeneralSecurityException {
    String header =
        URL.encodeToString(
            AppleClient.JSON.writeValueAsBytes(Map.of("alg", "ES256", "kid", key.id)));
    String body =
        URL.encodeToString(
            AppleClient.JSON.writeValueAsBytes(
                Map.of(
                    "iss",
                    key.team,
                    "aud",
                    AppleSecrets.ISSUER,
                    "sub",
                    secrets.bundle,
                    "iat",
                    now,
                    "exp",
                    now + 300)));
    String data = header + "." + body;
    var signer = Signature.getInstance("SHA256withECDSAinP1363Format");
    signer.initSign(key.signing);
    signer.update(data.getBytes(UTF_8));
    return data + "." + URL.encodeToString(signer.sign());
  }
}
