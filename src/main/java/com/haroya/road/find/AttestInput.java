package com.haroya.road.find;

import com.haroya.road.common.ApiException;
import java.util.Base64;

enum AttestInput {
  ATTESTATION("invalid_attestation"),
  ASSERTION("invalid_assertion");

  private final String code;

  AttestInput(String code) {
    this.code = code;
  }

  ApiException invalid() {
    return ApiException.badRequest(code);
  }

  byte[] decode(String value, int min, int max) {
    if (value == null || value.length() > 4 * ((max + 2) / 3)) throw invalid();
    byte[] decoded;
    try {
      decoded = Base64.getDecoder().decode(value);
    } catch (IllegalArgumentException e) {
      throw invalid();
    }
    if (decoded.length < min
        || decoded.length > max
        || !Base64.getEncoder().encodeToString(decoded).equals(value)) throw invalid();
    return decoded;
  }
}
