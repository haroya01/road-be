package com.haroya.road.riders;

import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class Pieces {
  private final EntityManager em;
  private final Tickets tickets;

  Pieces(EntityManager em, Tickets tickets) {
    this.em = em;
    this.tickets = tickets;
  }

  record Time(
      String line,
      String station,
      String toward,
      String dayKind,
      LocalDate day,
      int minute,
      Grade grade) {}

  record Run(
      String line,
      String from,
      String to,
      boolean fromStop,
      boolean toStop,
      String dayKind,
      String band,
      int seconds,
      Grade grade) {}

  record Grade(String name, String basis) {}

  record Took(
      String from,
      String to,
      boolean fromStop,
      boolean toStop,
      String dayKind,
      String band,
      int seconds,
      long seen) {}

  @Transactional
  void add(String ticket, Time time) {
    tickets.spend(ticket);
    em.createQuery(
            """
        insert into ObservedTime
          (id.line, id.station, id.dayKind, id.toward, id.serviceDay, id.minute, id.grade, id.basis, seen)
        values (:line, :station, :kind, :toward, :day, :minute, :grade, :basis, 1)
        on conflict do update set seen = seen + 1
        """)
        .setParameter("line", time.line)
        .setParameter("station", time.station)
        .setParameter("kind", time.dayKind)
        .setParameter("toward", time.toward)
        .setParameter("day", time.day)
        .setParameter("minute", time.minute)
        .setParameter("grade", time.grade.name)
        .setParameter("basis", time.grade.basis)
        .executeUpdate();
  }

  @Transactional
  void add(String ticket, Run run) {
    tickets.spend(ticket);
    em.createQuery(
            """
        insert into ObservedRun
          (id.line, id.fromStation, id.toStation, id.fromStop, id.toStop, id.dayKind, id.band,
           id.grade, id.basis, id.seconds, seen)
        values (:line, :from, :to, :fromStop, :toStop, :kind, :band, :grade, :basis, :seconds, 1)
        on conflict do update set seen = seen + 1
        """)
        .setParameter("line", run.line)
        .setParameter("from", run.from)
        .setParameter("to", run.to)
        .setParameter("fromStop", run.fromStop)
        .setParameter("toStop", run.toStop)
        .setParameter("kind", run.dayKind)
        .setParameter("band", run.band)
        .setParameter("grade", run.grade.name)
        .setParameter("basis", run.grade.basis)
        .setParameter("seconds", run.seconds)
        .executeUpdate();
  }

  @Transactional(readOnly = true)
  List<Took> runs(String line) {
    return em.createQuery(
            """
        select new com.haroya.road.riders.Pieces$Took(
          r.id.fromStation, r.id.toStation, r.id.fromStop, r.id.toStop, r.id.dayKind, r.id.band,
          r.id.seconds, sum(r.seen))
        from ObservedRun r where r.id.line = :line
        group by r.id.fromStation, r.id.toStation, r.id.fromStop, r.id.toStop, r.id.dayKind,
          r.id.band, r.id.seconds
        order by r.id.fromStation, r.id.toStation, r.id.fromStop, r.id.toStop, r.id.dayKind,
          r.id.band, r.id.seconds
        """,
            Took.class)
        .setParameter("line", line)
        .getResultList();
  }
}
