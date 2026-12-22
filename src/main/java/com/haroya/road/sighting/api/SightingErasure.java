package com.haroya.road.sighting.api;

import com.haroya.road.storage.api.PhotoObjects;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class SightingErasure {
  private final EntityManager em;
  private final PhotoObjects objects;

  SightingErasure(EntityManager em, PhotoObjects objects) {
    this.em = em;
    this.objects = objects;
  }

  public void erase(UUID id) {
    var photos =
        em.createQuery(
                "select p.fullKey,p.thumbKey from SightingPhoto p join Sighting s on s.id=p.sighting where s.deviceId=:id",
                Object[].class)
            .setParameter("id", id)
            .getResultList();
    var keys = new ArrayList<String>();
    for (var pair : photos) {
      keys.add((String) pair[0]);
      keys.add((String) pair[1]);
    }
    objects.deleteAfterCommit(keys);

    em.createQuery(
            "delete from SightingPhoto where sighting in (select id from Sighting where deviceId=:id)")
        .setParameter("id", id)
        .executeUpdate();
    em.createQuery("delete from Sighting where deviceId=:id")
        .setParameter("id", id)
        .executeUpdate();
  }
}
