package com.haroya.road.find;

import static com.haroya.road.find.AttestInput.ATTESTATION;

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
    byte[] keyId = ATTESTATION.decode(request.keyId(), 32, 32);
    byte[] challenge = ATTESTATION.decode(request.challenge(), 32, 32);
    byte[] attestation = ATTESTATION.decode(request.attestation(), 1, 65536);
    keys.register(verifier.verify(keyId, attestation, challenge), challenge);
  }
}
