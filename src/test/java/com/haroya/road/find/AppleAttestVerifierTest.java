package com.haroya.road.find;

import static com.haroya.road.find.SyntheticAttestation.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.common.ApiException;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class AppleAttestVerifierTest {
  @Test
  void syntheticProductionProofRequiresProductionAndTrustedRoot() throws Exception {
    var authority = new SyntheticAttestation();
    var device = pair();
    byte[] challenge = new byte[32];
    var body = authority.request(device, challenge, Fault.PRODUCTION);
    var attestation = Base64.getDecoder().decode(body.get("attestation"));
    var keyId = hash(point(device));
    var production = new AppleAttestVerifier(APP, "production", authority.root);
    var verified = production.verify(keyId, attestation, challenge);
    assertThat(verified.publicKey).isEqualTo(device.getPublic().getEncoded());
    assertThat(verified.environment).isEqualTo("production");
    var development =
        Base64.getDecoder()
            .decode(authority.request(device, challenge, Fault.NONE).get("attestation"));
    assertThatThrownBy(() -> production.verify(keyId, development, challenge))
        .isInstanceOf(ApiException.class);
    var apple =
        new AppleAttestVerifier(APP, "production", new AttestConfiguration().appAttestRoot());
    assertThatThrownBy(() -> apple.verify(keyId, attestation, challenge))
        .isInstanceOf(ApiException.class);
  }

  @Test
  void configurationDoesNotFallBackToDevelopment() throws Exception {
    var root = new AttestConfiguration().appAttestRoot();
    assertThatThrownBy(() -> new AppleAttestVerifier(APP, "sandbox", root))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new AppleAttestVerifier("", "production", root))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new AppleAttestVerifier(APP, "", root))
        .isInstanceOf(IllegalArgumentException.class);
    var disabled = new AttestConfiguration().attestationVerifier("", "", root);
    assertThatThrownBy(() -> disabled.verify(new byte[32], new byte[1], new byte[32]))
        .isInstanceOf(ApiException.class);
  }
}
