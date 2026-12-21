package com.haroya.road.find;

import com.haroya.road.find.AttestationVerifier.VerifiedKey;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class AttestKeys {
  private final EntityManager em;
  private final Challenges challenges;
  private final Clock clock;

  AttestKeys(EntityManager em, Challenges challenges, Clock clock) {
    this.em = em;
    this.challenges = challenges;
    this.clock = clock;
  }

  @Transactional
  void register(VerifiedKey key, byte[] challenge) {
    if (!challenges.consume(challenge)) throw AttestInput.ATTESTATION.invalid();
    em.createQuery(
            """
        insert into AttestKey (keyId, publicKey, signCount, environment, registeredAt)
        values (:id, :key, 0L, :environment, :now)
        on conflict do update set keyId = excluded.keyId
        """)
        .setParameter("id", key.keyId)
        .setParameter("key", key.publicKey)
        .setParameter("environment", key.environment)
        .setParameter("now", LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
        .executeUpdate();
    if (!em.find(AttestKey.class, key.keyId).matches(key)) throw AttestInput.ATTESTATION.invalid();
  }
}

@Entity
@Table(name = "attest_keys")
@DynamicUpdate
class AttestKey {
  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 32)
  private byte[] keyId;

  @Column(nullable = false, length = 128)
  private byte[] publicKey;

  @Column(nullable = false)
  private long signCount;

  @Column(nullable = false, length = 11)
  private String environment;

  @Column(nullable = false)
  private LocalDateTime registeredAt;

  boolean matches(VerifiedKey key) {
    return environment.equals(key.environment) && Arrays.equals(publicKey, key.publicKey);
  }

  void verify(AttestationVerifier verifier, byte[] challenge, byte[] payload, byte[] assertion) {
    var key = new VerifiedKey(keyId, publicKey, environment);
    long next = verifier.verifyAssertion(key, signCount, challenge, payload, assertion);
    if (next <= signCount) throw AttestInput.ASSERTION.invalid();
    signCount = next;
  }
}
