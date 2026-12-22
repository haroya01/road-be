package com.haroya.road.record.api;

import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class RecordErasure {
  private final EntityManager em;

  RecordErasure(EntityManager em) {
    this.em = em;
  }

  public void erase(UUID id) {
    em.createQuery("delete from DeviceRecord where device=:id")
        .setParameter("id", id)
        .executeUpdate();
  }
}
