package com.haroya.road.find;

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

  default long verifyAssertion(
      VerifiedKey key, long counter, byte[] challenge, byte[] payload, byte[] assertion) {
    throw AttestInput.ASSERTION.invalid();
  }
}
