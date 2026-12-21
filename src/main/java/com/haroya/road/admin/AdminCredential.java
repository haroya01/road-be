package com.haroya.road.admin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.springframework.security.web.webauthn.api.*;

@Entity
@Table(name = "admin_credentials")
class AdminCredential {
  @Id
  @Column(length = 1023)
  private byte[] credentialId;

  @Column(updatable = false)
  long generation;

  @Column(updatable = false, columnDefinition = "LONGBLOB")
  @Lob
  private byte[] publicKey;

  @Column(updatable = false, columnDefinition = "LONGBLOB")
  @Lob
  private byte[] attestation;

  @Column(updatable = false, columnDefinition = "LONGBLOB")
  @Lob
  private byte[] clientData;

  @Column(updatable = false)
  private String transports;

  private long signatureCount;

  @Column(updatable = false)
  private boolean backupEligible;

  private boolean backedUp;

  @Column(updatable = false)
  private Instant createdAt;

  private Instant usedAt;

  protected AdminCredential() {}

  AdminCredential(long generation, CredentialRecord record, Instant now) {
    this.generation = generation;
    credentialId = record.getCredentialId().getBytes();
    publicKey = record.getPublicKey().getBytes();
    attestation = record.getAttestationObject().getBytes();
    clientData = record.getAttestationClientDataJSON().getBytes();
    transports =
        record.getTransports().stream()
            .map(AuthenticatorTransport::getValue)
            .sorted()
            .collect(Collectors.joining(","));
    backupEligible = record.isBackupEligible();
    createdAt = now;
    update(record, now);
  }

  void update(CredentialRecord record, Instant now) {
    signatureCount = record.getSignatureCount();
    backedUp = record.isBackupState();
    usedAt = now;
  }

  void backupState(boolean value) {
    backedUp = value;
  }

  CredentialRecord record(Bytes handle) {
    return ImmutableCredentialRecord.builder()
        .credentialId(new Bytes(credentialId))
        .userEntityUserId(handle)
        .credentialType(PublicKeyCredentialType.PUBLIC_KEY)
        .publicKey(new ImmutablePublicKeyCose(publicKey))
        .attestationObject(new Bytes(attestation))
        .attestationClientDataJSON(new Bytes(clientData))
        .signatureCount(signatureCount)
        .uvInitialized(true)
        .backupEligible(backupEligible)
        .backupState(backedUp)
        .transports(
            Arrays.stream(transports.split(","))
                .filter(t -> !t.isEmpty())
                .map(AuthenticatorTransport::valueOf)
                .collect(Collectors.toSet()))
        .created(createdAt)
        .lastUsed(usedAt)
        .label(Operator.NAME)
        .build();
  }
}
