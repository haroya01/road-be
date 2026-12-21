package com.haroya.road.find;

import java.util.Base64;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AttestKeyController {
  private final AttestationVerifier verifier;
  private final AttestKeys keys;

  AttestKeyController(AttestationVerifier verifier, AttestKeys keys) {
    this.verifier = verifier;
    this.keys = keys;
  }

  record Request(String keyId, String attestation, String challenge) {}

  @PostMapping("/api/attest/keys")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void register(@RequestBody Request request) {
    byte[] keyId = decode(request.keyId(), 32, 32);
    byte[] challenge = decode(request.challenge(), 32, 32);
    byte[] attestation = decode(request.attestation(), 1, 65536);
    keys.register(verifier.verify(keyId, attestation, challenge), challenge);
  }

  private static byte[] decode(String value, int min, int max) {
    if (value == null || value.length() > 4 * ((max + 2) / 3)) throw AttestationVerifier.invalid();
    byte[] decoded;
    try {
      decoded = Base64.getDecoder().decode(value);
    } catch (IllegalArgumentException e) {
      throw AttestationVerifier.invalid();
    }
    if (decoded.length < min
        || decoded.length > max
        || !Base64.getEncoder().encodeToString(decoded).equals(value))
      throw AttestationVerifier.invalid();
    return decoded;
  }
}
