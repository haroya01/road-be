package com.haroya.road.common;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

public record Tally(int order, String label, Source source) {
  public record Counts(long total, long today, long week) {}

  @FunctionalInterface
  public interface Source {
    Counts count(Instant today, Instant week);
  }

  public static Tally instants(
      EntityManager em, int order, String label, String entity, String field) {
    return new Tally(order, label, (today, week) -> count(em, entity, field, today, week));
  }

  public static Tally utc(EntityManager em, int order, String label, String entity, String field) {
    return new Tally(
        order, label, (today, week) -> count(em, entity, field, local(today), local(week)));
  }

  private static LocalDateTime local(Instant time) {
    return LocalDateTime.ofInstant(time, ZoneOffset.UTC);
  }

  private static Counts count(
      EntityManager em, String entity, String field, Object today, Object week) {
    return em.createQuery(
            """
            select count(e),count(case when e.%1$s>=:today then 1 end),count(case when e.%1$s>=:week then 1 end)
            from %2$s e
            """
                .formatted(field, entity),
            Counts.class)
        .setParameter("today", today)
        .setParameter("week", week)
        .getSingleResult();
  }
}
