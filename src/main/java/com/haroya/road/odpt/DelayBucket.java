package com.haroya.road.odpt;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "odpt_delays")
@IdClass(DelayBucket.Key.class)
class DelayBucket {
  record Key(String line, Instant bucket, String railway, String direction) {}

  @Id
  @Column(length = 16)
  private String line;

  @Id private Instant bucket;

  @Id
  @Column(length = 96)
  private String railway;

  @Id
  @Column(length = 96)
  private String direction;

  boolean challenge;
  private int trainCount;
  private int delayCount;
  private Double medianSeconds;
  private Integer p90Seconds;
  private Double delayedRatio;
  private Integer maxSeconds;
  private Instant observedAt;

  record Point(
      Instant bucket,
      String railway,
      String railDirection,
      int trainCount,
      int delayCount,
      Double medianSeconds,
      Integer p90Seconds,
      Double delayedRatio,
      Integer maxSeconds,
      Instant asOf) {}

  Point point() {
    return new Point(
        bucket,
        railway,
        direction.isEmpty() ? null : direction,
        trainCount,
        delayCount,
        medianSeconds,
        p90Seconds,
        delayedRatio,
        maxSeconds,
        observedAt);
  }

  static Instant start(Instant at) {
    return Instant.ofEpochSecond(Math.floorDiv(at.getEpochSecond(), 300) * 300);
  }

  static void save(EntityManager em, boolean challenge, LineDelays.Estimate estimate) {
    em.createQuery(
            """
      insert into DelayBucket (line,bucket,railway,direction,challenge,trainCount,delayCount,
          medianSeconds,p90Seconds,delayedRatio,maxSeconds,observedAt)
      values (:line,:bucket,:railway,:direction,:challenge,:trains,:delays,:median,:p90,:ratio,:max,:at)
      on conflict do update set trainCount=excluded.trainCount,delayCount=excluded.delayCount,
          medianSeconds=excluded.medianSeconds,p90Seconds=excluded.p90Seconds,
          delayedRatio=excluded.delayedRatio,maxSeconds=excluded.maxSeconds,observedAt=excluded.observedAt
      where observedAt < excluded.observedAt
      """)
        .setParameter("line", estimate.line())
        .setParameter("bucket", start(estimate.asOf()))
        .setParameter("railway", estimate.railway())
        .setParameter("direction", estimate.railDirection() == null ? "" : estimate.railDirection())
        .setParameter("challenge", challenge)
        .setParameter("trains", estimate.trainCount())
        .setParameter("delays", estimate.delayCount())
        .setParameter("median", estimate.medianSeconds())
        .setParameter("p90", estimate.p90Seconds())
        .setParameter("ratio", estimate.delayedRatio())
        .setParameter("max", estimate.maxSeconds())
        .setParameter("at", estimate.asOf())
        .executeUpdate();
  }
}
