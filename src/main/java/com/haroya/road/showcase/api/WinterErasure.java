package com.haroya.road.showcase.api;

import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class WinterErasure {
  private final EntityManager em;

  WinterErasure(EntityManager em) {
    this.em = em;
  }

  public void erase(UUID id) {
    em.createQuery("delete from WinterEntry where device=:id")
        .setParameter("id", id)
        .executeUpdate();
  }
}
