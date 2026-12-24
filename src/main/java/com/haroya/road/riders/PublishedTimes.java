package com.haroya.road.riders;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Table;
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PublishedTimes {
  private final EntityManager em;
  private final Folds folds;

  PublishedTimes(EntityManager em, Folds folds) {
    this.em = em;
    this.folds = folds;
  }

  record Time(String station, String toward, String day, int minute, String grade, int days) {}

  record Stop(String line, String station, long departures) {}

  @Transactional(readOnly = true)
  List<String> due() {
    return em.createQuery(
            """
        select m.id.line from ObservedMinute m union select p.id.line from PublishedTime p
        """,
            String.class)
        .getResultList();
  }

  @Transactional
  void publish(String line) {
    em.createQuery("delete from PublishedTime p where p.id.line = :line")
        .setParameter("line", line)
        .executeUpdate();
    folds
        .tables(line)
        .forEach(
            (stop, table) -> {
              int position = 0;
              for (var departure : table.departures())
                em.persist(new PublishedTime(line, stop, position++, departure));
            });
  }

  @Transactional(readOnly = true)
  List<Stop> stops() {
    return em.createQuery(
            """
        select p.id.line, p.id.station, count(p) from PublishedTime p
        group by p.id.line, p.id.station order by p.id.line, p.id.station
        """,
            Stop.class)
        .getResultList();
  }

  @Transactional(readOnly = true)
  List<Time> times(String line) {
    return em.createQuery(
            """
        select p.id.station, p.id.toward, p.id.dayKind, p.minute, p.grade, p.days
        from PublishedTime p where p.id.line = :line
        order by p.id.station, p.id.toward, p.id.dayKind, p.id.position
        """,
            Time.class)
        .setParameter("line", line)
        .getResultList();
  }
}

@Entity
@Table(name = "published_times")
class PublishedTime {
  @Embeddable
  record Key(
      @Column(length = 32) String line,
      @Column(length = 16) String station,
      @Column(length = 16) String toward,
      @Column(length = 8) String dayKind,
      int position) {}

  @EmbeddedId private Key id;

  @JdbcTypeCode(SqlTypes.SMALLINT)
  @Column(nullable = false)
  private int minute;

  @Column(length = 32, nullable = false)
  private String grade;

  @Column(nullable = false)
  private int days;

  protected PublishedTime() {}

  PublishedTime(String line, Folds.Stop stop, int position, Merge.Departure departure) {
    id = new Key(line, stop.station(), stop.side().toward(), stop.side().dayKind(), position);
    minute = departure.minute();
    grade = departure.grade() == null ? "" : departure.grade();
    days = departure.days();
  }
}
