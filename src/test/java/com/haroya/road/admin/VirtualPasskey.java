package com.haroya.road.admin;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.webauthn4j.converter.util.ObjectConverter;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class VirtualPasskey {
  static final JsonMapper JSON = JsonMapper.builder().build();
  static final String HOST = "admin.test";
  static final String PUBLIC = "https://" + HOST;
  static final String INTERNAL = PUBLIC + ":8443";
  private final KeyPair pair;
  private final byte[] id;
  String handle;
  String rp = HOST;

  VirtualPasskey() throws Exception {
    this(UUID.randomUUID().toString().getBytes(UTF_8));
  }

  VirtualPasskey(byte[] id) throws Exception {
    this.id = id;
    var generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(256);
    pair = generator.generateKeyPair();
  }

  static String encode(byte[] data) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
  }

  static byte[] hash(byte[] data) throws Exception {
    return MessageDigest.getInstance("SHA-256").digest(data);
  }

  private static byte[] coordinate(BigInteger n) {
    var bytes = n.toByteArray();
    byte[] padded = new byte[32];
    int length = Math.min(32, bytes.length);
    System.arraycopy(bytes, bytes.length - length, padded, 32 - length, length);
    return padded;
  }

  String answer(JsonNode options, String origin, boolean verified) throws Exception {
    boolean create = options.has("user");
    byte[] client =
        JSON.writeValueAsBytes(
            Map.of(
                "type",
                create ? "webauthn.create" : "webauthn.get",
                "challenge",
                options.get("challenge").asString(),
                "origin",
                origin,
                "crossOrigin",
                false));
    var auth =
        ByteBuffer.allocate(1024 + id.length)
            .put(hash(rp.getBytes(UTF_8)))
            .put((byte) (1 | (verified ? 4 : 0) | (create ? 64 : 0)))
            .putInt(0);
    Map<String, ?> response;
    if (create) {
      handle = options.at("/user/id").asString();
      var point = ((ECPublicKey) pair.getPublic()).getW();
      var cbor = new ObjectConverter().getCborConverter();
      var key =
          cbor.writeValueAsBytes(
              Map.of(
                  1,
                  2,
                  3,
                  -7,
                  -1,
                  1,
                  -2,
                  coordinate(point.getAffineX()),
                  -3,
                  coordinate(point.getAffineY())));
      auth.put(new byte[16]).putShort((short) id.length).put(id).put(key);
      var attestation =
          cbor.writeValueAsBytes(
              Map.of(
                  "fmt",
                  "none",
                  "attStmt",
                  Map.of(),
                  "authData",
                  Arrays.copyOf(auth.array(), auth.position())));
      response =
          Map.of(
              "clientDataJSON",
              encode(client),
              "attestationObject",
              encode(attestation),
              "transports",
              new String[] {"internal"});
    } else {
      var data = Arrays.copyOf(auth.array(), auth.position());
      var signature = Signature.getInstance("SHA256withECDSA");
      signature.initSign(pair.getPrivate());
      signature.update(data);
      signature.update(hash(client));
      response =
          Map.of(
              "clientDataJSON",
              encode(client),
              "authenticatorData",
              encode(data),
              "signature",
              encode(signature.sign()),
              "userHandle",
              handle);
    }
    return JSON.writeValueAsString(
        Map.of(
            "id",
            encode(id),
            "rawId",
            encode(id),
            "type",
            "public-key",
            "response",
            response,
            "clientExtensionResults",
            Map.of()));
  }
}
