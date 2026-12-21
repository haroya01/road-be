package com.haroya.road.find;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class Challenges {
  private static final int CLEANUP_BATCH = 1000;
  private final EntityManager em;
  private final Clock clock;

  Challenges(EntityManager em, Clock clock) {
    this.em = em;
    this.clock = clock;
  }

  @Transactional
  void insert(AttestChallenge challenge) {
    em.persist(challenge);
  }

  @Transactional
  boolean consume(byte[] challenge) {
    return em.createQuery(
                "delete from AttestChallenge c where c.challengeHash = :hash and c.expiresAt > :now")
            .setParameter("hash", AttestChallenge.digest(challenge))
            .setParameter("now", now())
            .executeUpdate()
        == 1;
  }

  @Transactional
  void deleteExpired() {
    var cutoff = now();
    var expired =
        em.createQuery(
                "select c.challengeHash from AttestChallenge c where c.expiresAt <= :cutoff order by c.expiresAt, c.challengeHash",
                byte[].class)
            .setParameter("cutoff", cutoff)
            .setMaxResults(CLEANUP_BATCH)
            .getResultList();
    if (!expired.isEmpty()) {
      em.createQuery(
              "delete from AttestChallenge c where c.challengeHash in :expired and c.expiresAt <= :cutoff")
          .setParameter("expired", expired)
          .setParameter("cutoff", cutoff)
          .executeUpdate();
    }
  }

  private LocalDateTime now() {
    return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
  }
}
