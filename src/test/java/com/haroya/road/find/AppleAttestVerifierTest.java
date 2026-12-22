package com.haroya.road.find;

import static com.haroya.road.find.SyntheticAttestation.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.common.ApiException;
import com.haroya.road.find.AttestationVerifier.VerifiedKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

  @ParameterizedTest
  @ValueSource(ints = {0x40, 0xc0, 0x00, 0x80})
  void assertionsAreReadWithAndWithoutExtensions(int flags) throws Exception {
    var device = pair();
    var verifier =
        new AppleAttestVerifier(APP, "production", new AttestConfiguration().appAttestRoot());
    var key = new VerifiedKey(hash(point(device)), device.getPublic().getEncoded(), "production");
    byte[] challenge = new byte[32], payload = "{}".getBytes(UTF_8);
    byte[] tail = (flags & 0x80) == 0 ? new byte[0] : extensions();
    byte[] good = assertion(device, APP, flags, 7, tail, payload);
    assertThat(verifier.verifyAssertion(key, 6, challenge, payload, good)).isEqualTo(7);

    var refused = new LinkedHashMap<String, byte[]>();
    refused.put("other app", assertion(device, APP + ".other", flags, 7, tail, payload));
    refused.put("other key", assertion(pair(), APP, flags, 7, tail, payload));
    refused.put("other payload", assertion(device, APP, flags, 7, tail, new byte[] {1}));
    refused.put("old count", assertion(device, APP, flags, 6, tail, payload));
    refused.put("flag without its data", assertion(device, APP, flags ^ 0x80, 7, tail, payload));
    refused.put("truncated", Arrays.copyOf(good, good.length - 1));
    refused.put("not CBOR", new byte[] {1, 2, 3});
    byte[] touched = good.clone();
    int at = indexOf(good, hash(APP.getBytes(UTF_8))) + 36;
    touched[at] ^= 0x10;
    refused.put("touched count", touched);
    if (tail.length > 0) {
      byte[] edited = good.clone();
      edited[at + 5] ^= 1;
      refused.put("touched extension", edited);
    }
    refused.forEach(
        (name, assertion) ->
            assertThatThrownBy(
                    () -> verifier.verifyAssertion(key, 6, challenge, payload, assertion))
                .as(name)
                .isInstanceOf(ApiException.class));
  }

  private static int indexOf(byte[] bytes, byte[] part) {
    for (int i = 0; i + part.length <= bytes.length; i++)
      if (Arrays.equals(bytes, i, i + part.length, part, 0, part.length)) return i;
    throw new AssertionError();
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
