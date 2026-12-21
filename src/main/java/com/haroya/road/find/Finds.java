package com.haroya.road.find;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Table;
import java.util.Arrays;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class Finds {
  private final EntityManager em;
  private final Challenges challenges;
  private final AttestationVerifier verifier;

  Finds(EntityManager em, Challenges challenges, AttestationVerifier verifier) {
    this.em = em;
    this.challenges = challenges;
    this.verifier = verifier;
  }

  @Transactional
  void submit(byte[] id, String quest, byte[] challenge, byte[] payload, byte[] assertion) {
    var key = em.find(AttestKey.class, id, LockModeType.PESSIMISTIC_WRITE);
    if (key == null || !challenges.consume(challenge)) throw AttestInput.ASSERTION.invalid();
    key.verify(verifier, challenge, payload, assertion);
    em.flush();
    em.createQuery(
            """
        insert into Find (keyId, quest) values (:id, :quest)
        on conflict do update set quest = excluded.quest
        """)
        .setParameter("id", id)
        .setParameter("quest", quest)
        .executeUpdate();
  }
}

@Entity
@Table(name = "finds")
@IdClass(Find.Key.class)
class Find {
  static class Key {
    private byte[] keyId;
    private String quest;

    @Override
    public boolean equals(Object other) {
      return other instanceof Key key
          && Arrays.equals(keyId, key.keyId)
          && Objects.equals(quest, key.quest);
    }

    @Override
    public int hashCode() {
      return 31 * Arrays.hashCode(keyId) + Objects.hashCode(quest);
    }
  }

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 32)
  private byte[] keyId;

  @Id
  @Column(length = 128)
  private String quest;
}
