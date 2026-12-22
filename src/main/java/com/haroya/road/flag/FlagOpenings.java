package com.haroya.road.flag;

import jakarta.persistence.EntityManager;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
class FlagOpenings {
  private final EntityManager em;

  FlagOpenings(EntityManager em) {
    this.em = em;
  }

  private record Waiting(long flag, String station, long receivedAt) {}

  void apply(UUID viewer, long day, Set<UUID> blocked, List<Alight> history) {
    var latest = new HashMap<String, Long>();
    for (var event : history) latest.merge(event.station(), event.time(), Math::max);
    var waiting =
        em.createQuery(
                """
        select r.flag,f.station,r.receivedAt from FlagReceipt r join PeopleFlag f on f.id=r.flag
        where r.viewer=:viewer and r.hidden=false and r.openedDay is null and r.expiresDay>:day
          and f.moderationHidden=false and f.author not in :blocked
        """,
                Waiting.class)
            .setParameter("viewer", viewer)
            .setParameter("day", day)
            .setParameter("blocked", blocked)
            .getResultList();
    var ids =
        waiting.stream()
            .filter(r -> latest.getOrDefault(r.station, 0L) > r.receivedAt)
            .map(Waiting::flag)
            .toList();
    if (!ids.isEmpty()) open(viewer, day, ids);
  }

  void open(UUID viewer, long day, List<Long> ids) {
    em.createQuery(
            """
        update FlagReceipt r set r.openedDay=:day
        where r.viewer=:viewer and r.flag in :ids
          and r.hidden=false and r.openedDay is null and r.expiresDay>:day
          and exists (select 1 from PeopleFlag f where f.id=r.flag and f.moderationHidden=false)
        """)
        .setParameter("viewer", viewer)
        .setParameter("day", day)
        .setParameter("ids", ids)
        .executeUpdate();
  }
}
