package com.haroya.road.odpt;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.LocalDate;

@Entity
@Table(name = "odpt_delay_steps")
@IdClass(DelayStep.Key.class)
class DelayStep {
  record Key(
      LocalDate day,
      byte hour,
      String railway,
      String direction,
      String trainType,
      String station,
      short beforeMinutes,
      short afterMinutes) {}

  @Id private LocalDate day;
  @Id private byte hour;

  @Id
  @Column(length = 96)
  private String railway;

  @Id
  @Column(length = 96)
  private String direction;

  @Id
  @Column(length = 96)
  private String trainType;

  @Id
  @Column(length = 16)
  private String station;

  @Id private short beforeMinutes;
  @Id private short afterMinutes;
  private boolean challenge;
  private int trains;

  static void add(EntityManager em, boolean challenge, Key key, int trains) {
    em.createQuery(
            """
      insert into DelayStep (day,hour,railway,direction,trainType,station,beforeMinutes,afterMinutes,
          challenge,trains)
      values (:day,:hour,:railway,:direction,:type,:station,:before,:after,:challenge,:trains)
      on conflict do update set trains = trains + excluded.trains
      """)
        .setParameter("day", key.day())
        .setParameter("hour", key.hour())
        .setParameter("railway", key.railway())
        .setParameter("direction", key.direction())
        .setParameter("type", key.trainType())
        .setParameter("station", key.station())
        .setParameter("before", key.beforeMinutes())
        .setParameter("after", key.afterMinutes())
        .setParameter("challenge", challenge)
        .setParameter("trains", trains)
        .executeUpdate();
  }
}
