package com.haroya.road.find;

import com.webauthn4j.anchor.KeyStoreTrustAnchorRepository;
import com.webauthn4j.appattest.DeviceCheckManager;
import com.webauthn4j.appattest.authenticator.DCAppleDeviceImpl;
import com.webauthn4j.appattest.data.DCAssertion;
import com.webauthn4j.appattest.data.DCAssertionData;
import com.webauthn4j.appattest.data.DCAssertionParameters;
import com.webauthn4j.appattest.data.DCAttestationParameters;
import com.webauthn4j.appattest.data.DCAttestationRequest;
import com.webauthn4j.appattest.data.attestation.statement.AppleAppAttestAttestationStatement;
import com.webauthn4j.appattest.server.DCServerProperty;
import com.webauthn4j.converter.util.ObjectConverter;
import com.webauthn4j.data.attestation.authenticator.AAGUID;
import com.webauthn4j.data.attestation.authenticator.AttestedCredentialData;
import com.webauthn4j.data.attestation.authenticator.AuthenticatorData;
import com.webauthn4j.data.attestation.authenticator.EC2COSEKey;
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier;
import com.webauthn4j.data.client.challenge.DefaultChallenge;
import com.webauthn4j.data.extension.authenticator.AuthenticationExtensionAuthenticatorOutput;
import com.webauthn4j.verifier.attestation.trustworthiness.certpath.DefaultCertPathTrustworthinessVerifier;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.spec.X509EncodedKeySpec;

final class AppleAttestVerifier implements AttestationVerifier {
  private final String appId;
  private final String environment;
  private final DeviceCheckManager manager;
  private final ObjectConverter objects = new ObjectConverter();

  AppleAttestVerifier(String appId, String environment, X509Certificate root)
      throws GeneralSecurityException, IOException {
    if (!appId.matches("[A-Z0-9]{10}\\.[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)*"))
      throw new IllegalArgumentException("APP_ATTEST_APP_ID");
    boolean production =
        switch (environment) {
          case "development" -> false;
          case "production" -> true;
          default -> throw new IllegalArgumentException("APP_ATTEST_ENVIRONMENT");
        };
    this.appId = appId;
    this.environment = environment;
    var store = KeyStore.getInstance("PKCS12");
    store.load(null, null);
    store.setCertificateEntry("app-attest", root);
    manager =
        new DeviceCheckManager(
            new DefaultCertPathTrustworthinessVerifier(new KeyStoreTrustAnchorRepository(store)));
    manager.getAttestationDataValidator().setProduction(production);
  }

  @Override
  public VerifiedKey verify(byte[] keyId, byte[] attestation, byte[] challenge) {
    var server = new DCServerProperty(appId, new DefaultChallenge(challenge));
    var request = new DCAttestationRequest(keyId, attestation, AttestChallenge.digest(challenge));
    try {
      var object =
          manager.validate(request, new DCAttestationParameters(server)).getAttestationObject();
      var statement = (AppleAppAttestAttestationStatement) object.getAttestationStatement();
      var publicKey =
          statement.getX5c().getEndEntityAttestationCertificate().getCertificate().getPublicKey();
      var credential = object.getAuthenticatorData().getAttestedCredentialData();
      if (publicKey.equals(credential.getCOSEKey().getPublicKey())) {
        return new VerifiedKey(keyId, publicKey.getEncoded(), environment);
      }
    } catch (RuntimeException e) {
      throw AttestInput.ATTESTATION.invalid();
    }
    throw AttestInput.ATTESTATION.invalid();
  }

  @Override
  public long verifyAssertion(
      VerifiedKey key, long counter, byte[] challenge, byte[] payload, byte[] assertion) {
    if (!environment.equals(key.environment)) throw AttestInput.ASSERTION.invalid();
    try {
      var publicKey =
          (ECPublicKey)
              KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(key.publicKey));
      var credential =
          new AttestedCredentialData(
              AAGUID.NULL, key.keyId, EC2COSEKey.create(publicKey, COSEAlgorithmIdentifier.ES256));
      var device = new DCAppleDeviceImpl(credential, null, counter, null);
      byte[] signed = AttestChallenge.digest(payload);
      var server = new DCServerProperty(appId, signed);
      var data = read(key.keyId, assertion, signed);
      return manager
          .validate(data, new DCAssertionParameters(server, device))
          .getAuthenticatorData()
          .getSignCount();
    } catch (GeneralSecurityException | RuntimeException e) {
      throw AttestInput.ASSERTION.invalid();
    }
  }

  private DCAssertionData read(byte[] keyId, byte[] assertion, byte[] clientDataHash) {
    var parsed = objects.getCborMapper().readValue(assertion, DCAssertion.class);
    byte[] raw = parsed.getAuthenticatorData();
    var fixed = ByteBuffer.wrap(raw);
    byte[] app = new byte[32];
    fixed.get(app);
    byte flags = fixed.get();
    long count = Integer.toUnsignedLong(fixed.getInt());
    if (fixed.hasRemaining() != AuthenticatorData.checkFlagED(flags))
      throw AttestInput.ASSERTION.invalid();
    var fields =
        new AuthenticatorData<AuthenticationExtensionAuthenticatorOutput>(app, flags, count);
    return new DCAssertionData(keyId, fields, raw, clientDataHash, parsed.getSignature());
  }
}
