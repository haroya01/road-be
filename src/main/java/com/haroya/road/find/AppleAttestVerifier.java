package com.haroya.road.find;

import com.webauthn4j.anchor.KeyStoreTrustAnchorRepository;
import com.webauthn4j.appattest.DeviceCheckManager;
import com.webauthn4j.appattest.data.DCAttestationParameters;
import com.webauthn4j.appattest.data.DCAttestationRequest;
import com.webauthn4j.appattest.data.attestation.statement.AppleAppAttestAttestationStatement;
import com.webauthn4j.appattest.server.DCServerProperty;
import com.webauthn4j.data.client.challenge.DefaultChallenge;
import com.webauthn4j.verifier.attestation.trustworthiness.certpath.DefaultCertPathTrustworthinessVerifier;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;

final class AppleAttestVerifier implements AttestationVerifier {
  private final String appId;
  private final String environment;
  private final DeviceCheckManager manager;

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
      throw AttestationVerifier.invalid();
    }
    throw AttestationVerifier.invalid();
  }
}
