package com.haroya.road.riders;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.IsoFields;
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class SigningKeys {
  static final int MONTHS = 3;
  static final int GRACE_DAYS = 8;
  private static final int AHEAD = 4;
  private static final DateTimeFormatter ID = DateTimeFormatter.ofPattern("uuuu'Q'q");
  private final EntityManager em;

  SigningKeys(EntityManager em) {
    this.em = em;
  }

  record Public(String id, LocalDate signsFrom, byte[] spki) {
    LocalDate signsUntil() {
      return signsFrom.plusMonths(MONTHS);
    }

    LocalDate acceptsUntil() {
      return signsUntil().plusDays(GRACE_DAYS);
    }
  }

  static LocalDate quarter(LocalDate day) {
    return day.with(IsoFields.DAY_OF_QUARTER, 1);
  }

  static LocalDate oldest(LocalDate today) {
    return quarter(today.minusDays(GRACE_DAYS));
  }

  @Transactional
  void prepare(LocalDate today) {
    for (int i = 0; i <= AHEAD; i++) {
      var from = quarter(today).plusMonths((long) i * MONTHS);
      String id = ID.format(from);
      if (em.find(ObservedKey.class, id) != null) continue;
      var pair = BlindRsa.generate();
      em.createQuery(
              """
          insert into ObservedKey (id, signsFrom, publicKey, privateKey)
          values (:id, :from, :public, :private)
          on conflict do nothing
          """)
          .setParameter("id", id)
          .setParameter("from", from)
          .setParameter("public", pair.getPublic().getEncoded())
          .setParameter("private", pair.getPrivate().getEncoded())
          .executeUpdate();
    }
  }

  @Transactional(readOnly = true)
  List<Public> accepting(LocalDate today) {
    return em.createQuery(
            """
        select k.id, k.signsFrom, k.publicKey from ObservedKey k
        where k.signsFrom >= :oldest order by k.signsFrom
        """,
            Public.class)
        .setParameter("oldest", oldest(today))
        .getResultList();
  }

  @Transactional(readOnly = true)
  @Nullable Public accepting(String id, LocalDate today) {
    return em.createQuery(
            """
        select k.id, k.signsFrom, k.publicKey from ObservedKey k
        where k.id = :id and k.signsFrom >= :oldest
        """,
            Public.class)
        .setParameter("id", id)
        .setParameter("oldest", oldest(today))
        .getSingleResultOrNull();
  }

  @Transactional(readOnly = true)
  @Nullable ObservedKey signing(LocalDate today) {
    return em.find(ObservedKey.class, ID.format(today));
  }
}

@Entity
@Table(name = "observed_keys")
class ObservedKey {
  @Id
  @JdbcTypeCode(SqlTypes.CHAR)
  @Column(length = 6)
  private String id;

  @Column(nullable = false)
  private LocalDate signsFrom;

  @Column(nullable = false, length = 512)
  private byte[] publicKey;

  @Column(nullable = false, length = 2048)
  private byte[] privateKey;

  String id() {
    return id;
  }

  byte[] privateKey() {
    return privateKey;
  }
}
