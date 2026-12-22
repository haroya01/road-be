package com.haroya.road.flag;

import com.haroya.road.device.api.DeviceLifecycle;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class FlagRepository {
  private final EntityManager em;
  private final FlagPhotoStore photos;
  private final DeviceLifecycle lifecycle;

  FlagRepository(DeviceLifecycle lifecycle, EntityManager em, FlagPhotoStore photos) {
    this.lifecycle = lifecycle;
    this.em = em;
    this.photos = photos;
  }

  @Transactional
  void insert(PeopleFlag flag, byte[] jpeg) {
    lifecycle.requireActive(flag.author());
    em.persist(flag);
    if (jpeg != null) photos.save(flag.id(), jpeg);
  }

  @Transactional(readOnly = true)
  PeopleFlag existing(UUID author, byte[] requestHash) {
    return em.createQuery(
            "select f from PeopleFlag f where f.author=:author and f.requestHash=:requestHash",
            PeopleFlag.class)
        .setParameter("author", author)
        .setParameter("requestHash", requestHash)
        .getSingleResult();
  }
}
