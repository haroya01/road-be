package com.haroya.road.community;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.stereotype.Repository;

@Repository
class AgreementRepository {
  private final EntityManager em;

  AgreementRepository(EntityManager em) {
    this.em = em;
  }

  record Tally(long agreements, boolean agreed) {}

  Tally setPost(long id, UUID device, boolean on) {
    em.createQuery(
            on
                ? """
                  insert into PostAgreement (postId, deviceId) values (:id, :device)
                  on conflict do update set deviceId = excluded.deviceId
                  """
                : "delete from PostAgreement where postId = :id and deviceId = :device")
        .setParameter("id", id)
        .setParameter("device", device)
        .executeUpdate();
    long count =
        em.createQuery("select count(*) from PostAgreement where postId = :id", Long.class)
            .setParameter("id", id)
            .getSingleResult();
    return new Tally(count, on);
  }

  Tally setOfficial(String line, Instant issuedAt, UUID device, boolean on) {
    em.createQuery(
            on
                ? """
                  insert into OfficialAgreement (lineId, issuedAt, deviceId)
                  values (:line, :issuedAt, :device)
                  on conflict do update set deviceId = excluded.deviceId
                  """
                : """
                  delete from OfficialAgreement
                  where lineId = :line and issuedAt = :issuedAt and deviceId = :device
                  """)
        .setParameter("line", line)
        .setParameter("issuedAt", issuedAt)
        .setParameter("device", device)
        .executeUpdate();
    return em.createQuery(
            """
            select count(*), count(case when deviceId = :device then 1 end) > 0
            from OfficialAgreement where lineId = :line and issuedAt = :issuedAt
            """,
            Tally.class)
        .setParameter("line", line)
        .setParameter("issuedAt", issuedAt)
        .setParameter("device", device)
        .getSingleResult();
  }

  @Entity(name = "PostAgreement")
  @Table(name = "community_agreements")
  @IdClass(PostAgreement.Key.class)
  static class PostAgreement {
    record Key(long postId, UUID deviceId) {}

    @Id private long postId;

    @Id
    @JdbcTypeCode(SqlTypes.BINARY)
    @Column(length = 16)
    private UUID deviceId;
  }

  @Entity(name = "OfficialAgreement")
  @Table(name = "community_official_agreements")
  @IdClass(OfficialAgreement.Key.class)
  static class OfficialAgreement {
    record Key(String lineId, Instant issuedAt, UUID deviceId) {}

    @Id
    @Column(length = 32)
    private String lineId;

    @Id private Instant issuedAt;

    @Id
    @JdbcTypeCode(SqlTypes.BINARY)
    @Column(length = 16)
    private UUID deviceId;
  }
}
