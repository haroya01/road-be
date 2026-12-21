package com.haroya.road.find;

import com.haroya.road.common.ApiException;

interface AttestationVerifier {
  final class VerifiedKey {
    final byte[] keyId;
    final byte[] publicKey;
    final String environment;

    VerifiedKey(byte[] keyId, byte[] publicKey, String environment) {
      this.keyId = keyId.clone();
      this.publicKey = publicKey.clone();
      this.environment = environment;
    }
  }

  VerifiedKey verify(byte[] keyId, byte[] attestation, byte[] challenge);

  static ApiException invalid() {
    return ApiException.badRequest("invalid_attestation");
  }
}
