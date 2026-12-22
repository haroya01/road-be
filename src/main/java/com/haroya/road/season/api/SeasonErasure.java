package com.haroya.road.season.api;

import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class SeasonErasure {
  private final EntityManager em;

  SeasonErasure(EntityManager em) {
    this.em = em;
  }

  public void erase(UUID id) {
    em.createQuery("delete from RankingReport where subject=:id")
        .setParameter("id", id)
        .executeUpdate();
    em.createQuery("update RankingReport set reporter=null where reporter=:id")
        .setParameter("id", id)
        .executeUpdate();
    em.createQuery("delete from QuestCompletion where device=:id")
        .setParameter("id", id)
        .executeUpdate();
    em.createQuery("delete from MonthlyScore where device=:id")
        .setParameter("id", id)
        .executeUpdate();
    em.createQuery("delete from AllTimeScore where device=:id")
        .setParameter("id", id)
        .executeUpdate();
    em.createQuery("delete from RankingExclusion where device=:id")
        .setParameter("id", id)
        .executeUpdate();
  }
}
