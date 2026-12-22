package com.haroya.road.device;

import jakarta.persistence.*;

@Entity
@Table(name = "apple_revocations")
class AppleRevocation {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;

  @Column(length = 4124)
  byte[] ciphertext;

  long retryAt;
  long expiresAt;

  protected AppleRevocation() {}

  AppleRevocation(byte[] ciphertext, long now) {
    this.ciphertext = ciphertext;
    retryAt = now;
    expiresAt = now + 7 * 86400;
  }
}
