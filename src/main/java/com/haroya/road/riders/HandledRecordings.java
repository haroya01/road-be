package com.haroya.road.riders;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class HandledRecordings {
  private static final Duration KEPT = Duration.ofDays(40);
  private final EntityManager em;
  private final Clock clock;

  HandledRecordings(EntityManager em, Clock clock) {
    this.em = em;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  Map<String, Instant> times() {
    return em
        .createQuery("select h from HandledRecording h", HandledRecording.class)
        .getResultList()
        .stream()
        .collect(Collectors.toMap(h -> h.name, h -> h.handledAt.toInstant(ZoneOffset.UTC)));
  }

  @Transactional
  int add(List<String> names) {
    if (names.isEmpty()) return 0;
    var seen =
        new HashSet<>(
            em.createQuery(
                    "select h.name from HandledRecording h where h.name in :names", String.class)
                .setParameter("names", names)
                .getResultList());
    var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    var added = names.stream().filter(n -> !seen.contains(n)).toList();
    added.forEach(n -> em.persist(new HandledRecording(n, now)));
    return added.size();
  }

  @Transactional
  int remove(List<String> names) {
    if (names.isEmpty()) return 0;
    return em.createQuery("delete from HandledRecording h where h.name in :names")
        .setParameter("names", names)
        .executeUpdate();
  }

  @Transactional
  int forget() {
    return em.createQuery("delete from HandledRecording h where h.handledAt < :before")
        .setParameter(
            "before", LocalDateTime.ofInstant(clock.instant().minus(KEPT), ZoneOffset.UTC))
        .executeUpdate();
  }
}

@Entity
@Table(name = "handled_recordings")
class HandledRecording {
  @Id
  @Column(length = 80)
  String name;

  @Column(nullable = false)
  LocalDateTime handledAt;

  protected HandledRecording() {}

  HandledRecording(String name, LocalDateTime handledAt) {
    this.name = name;
    this.handledAt = handledAt;
  }
}
