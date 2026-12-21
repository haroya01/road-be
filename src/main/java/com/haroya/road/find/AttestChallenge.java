package com.haroya.road.find;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "attest_challenges")
class AttestChallenge {
  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 32)
  private byte[] challengeHash;

  @Column(nullable = false)
  private LocalDateTime expiresAt;

  protected AttestChallenge() {}

  AttestChallenge(byte[] challenge, Instant expires) {
    challengeHash = digest(challenge);
    expiresAt = LocalDateTime.ofInstant(expires, ZoneOffset.UTC);
  }

  static byte[] digest(byte[] challenge) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(challenge);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
