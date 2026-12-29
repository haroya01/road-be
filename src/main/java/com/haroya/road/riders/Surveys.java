package com.haroya.road.riders;

import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.riders.api.Surveyors;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class Surveys implements Surveyors {
  private final EntityManager em;
  private final DeviceLifecycle lifecycle;
  private final Clock clock;

  Surveys(EntityManager em, DeviceLifecycle lifecycle, Clock clock) {
    this.em = em;
    this.lifecycle = lifecycle;
    this.clock = clock;
  }

  record Stop(
      String station,
      @Nullable Integer arrived,
      @Nullable Integer departed,
      @Nullable Boolean stopped) {}

  record Ride(
      String line,
      LocalDate day,
      @Nullable String dayKind,
      String grade,
      String basis,
      List<Stop> stops) {}

  record Left(
      String toward, String dayKind, LocalDate day, int minute, String grade, String basis) {}

  @Override
  @Transactional(readOnly = true)
  public boolean contains(UUID device) {
    return em.createQuery("select s.device from Surveyor s where s.device = :device", UUID.class)
            .setParameter("device", device)
            .getSingleResultOrNull()
        != null;
  }

  @Override
  @Transactional
  public boolean appoint(UUID device) {
    lifecycle.requireActive(device);
    if (contains(device)) return false;
    em.persist(new Surveyor(device, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
    return true;
  }

  @Override
  @Transactional
  public boolean dismiss(UUID device) {
    return em.createQuery("delete from Surveyor s where s.device = :device")
            .setParameter("device", device)
            .executeUpdate()
        == 1;
  }

  @Transactional
  boolean put(UUID device, UUID id, Ride ride) {
    lifecycle.requireActive(device);
    if (!contains(device)) return false;
    remove(device, id);
    var key = new SurveyRide.Key(device, id);
    em.persist(new SurveyRide(key, ride));
    em.flush();
    var stops = ride.stops;
    for (int i = 0; i < stops.size(); i++)
      em.persist(
          new SurveyStop(
              new SurveyStop.Key(device, id, i),
              stops.get(i),
              i + 1 < stops.size() ? stops.get(i + 1).station : null));
    return true;
  }

  @Transactional
  boolean delete(UUID device, UUID id) {
    lifecycle.requireActive(device);
    if (!contains(device)) return false;
    remove(device, id);
    return true;
  }

  private void remove(UUID device, UUID id) {
    em.createQuery("delete from SurveyRide r where r.id.device = :device and r.id.ride = :ride")
        .setParameter("device", device)
        .setParameter("ride", id)
        .executeUpdate();
  }

  @Transactional(readOnly = true)
  List<Left> departures(String line, String station) {
    return em.createQuery(
            """
        select s.toward, r.dayKind, r.serviceDay, s.departed, r.grade, r.basis
        from SurveyStop s join SurveyRide r on r.id.device = s.id.device and r.id.ride = s.id.ride
        where s.station = :station and r.line = :line and r.dayKind is not null and s.stopped = true
          and s.departed is not null and s.toward is not null
        order by r.dayKind, s.toward, s.departed, r.serviceDay
        """,
            Left.class)
        .setParameter("line", line)
        .setParameter("station", station)
        .getResultList();
  }
}

@Entity
@Table(name = "surveyors")
class Surveyor {
  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID device;

  @Column(nullable = false)
  private LocalDateTime createdAt;

  protected Surveyor() {}

  Surveyor(UUID device, LocalDateTime createdAt) {
    this.device = device;
    this.createdAt = createdAt;
  }
}

@Entity
@Table(name = "survey_rides")
class SurveyRide {
  @Embeddable
  record Key(
      @JdbcTypeCode(SqlTypes.BINARY) @Column(length = 16) UUID device,
      @JdbcTypeCode(SqlTypes.BINARY) @Column(length = 16) UUID ride) {}

  @EmbeddedId private SurveyRide.Key id;

  @Column(nullable = false, length = 32)
  private String line;

  @Column(nullable = false)
  private LocalDate serviceDay;

  @Column(length = 8)
  private String dayKind;

  @Column(nullable = false, length = 32)
  private String grade;

  @Column(nullable = false, length = 7)
  private String basis;

  protected SurveyRide() {}

  SurveyRide(SurveyRide.Key id, Surveys.Ride ride) {
    this.id = id;
    line = ride.line();
    serviceDay = ride.day();
    dayKind = ride.dayKind();
    grade = ride.grade();
    basis = ride.basis();
  }
}

@Entity
@Table(name = "survey_stops")
class SurveyStop {
  @Embeddable
  record Key(
      @JdbcTypeCode(SqlTypes.BINARY) @Column(length = 16) UUID device,
      @JdbcTypeCode(SqlTypes.BINARY) @Column(length = 16) UUID ride,
      @JdbcTypeCode(SqlTypes.SMALLINT) int position) {}

  @EmbeddedId private SurveyStop.Key id;

  @Column(nullable = false, length = 16)
  private String station;

  @Column(length = 16)
  private String toward;

  @JdbcTypeCode(SqlTypes.SMALLINT)
  private Integer arrived;

  @JdbcTypeCode(SqlTypes.SMALLINT)
  private Integer departed;

  private Boolean stopped;

  protected SurveyStop() {}

  SurveyStop(SurveyStop.Key id, Surveys.Stop stop, @Nullable String toward) {
    this.id = id;
    this.toward = toward;
    station = stop.station();
    arrived = stop.arrived();
    departed = stop.departed();
    stopped = stop.stopped();
  }
}
