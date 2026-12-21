package com.haroya.road.season;

import com.haroya.road.season.api.QuestBadges;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class BadgeQuery implements QuestBadges {
  private final EntityManager em;
  private final Clock clock;

  BadgeQuery(EntityManager em, Clock clock) {
    this.em = em;
    this.clock = clock.withZone(ZoneId.of("Asia/Tokyo"));
  }

  @Override
  @Transactional(readOnly = true)
  public List<Badge> forDevice(UUID device) {
    return em.createQuery(
            """
        select c.seasonMonth, c.questId, q.title from QuestCompletion c
        join MonthlyQuest q on q.id = c.questId and q.seasonMonth = c.seasonMonth
        join MonthlyScore s on s.device = c.device and s.seasonMonth = c.seasonMonth
        where c.device = :device and c.seasonMonth < :currentMonth and s.visible = true
        and not exists (select 1 from RankingExclusion x where x.device = c.device)
        order by c.seasonMonth desc, q.displayOrder
        """,
            Badge.class)
        .setParameter("device", device)
        .setParameter("currentMonth", YearMonth.now(clock).toString())
        .getResultList();
  }
}
