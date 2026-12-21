package com.haroya.road.community;

import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
class CommunityBlockRepository {
  private final EntityManager em;

  CommunityBlockRepository(EntityManager em) {
    this.em = em;
  }

  boolean exists(UUID blocker, UUID blocked) {
    return em.find(CommunityBlock.class, new CommunityBlock.Pair(blocker, blocked)) != null;
  }

  void insert(CommunityBlock block) {
    em.persist(block);
    em.flush();
  }
}
