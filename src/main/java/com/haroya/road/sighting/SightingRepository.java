package com.haroya.road.sighting;

import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.sighting.api.SightingCounts;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class SightingRepository implements SightingCounts {
  private static final int DAILY_LIMIT = 30;
  private final EntityManager em;
  private final SightingPhotoStore photos;
  private final DeviceLifecycle lifecycle;

  SightingRepository(DeviceLifecycle lifecycle, EntityManager em, SightingPhotoStore photos) {
    this.lifecycle = lifecycle;
    this.em = em;
    this.photos = photos;
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  Sighting.Item insert(Sighting.Submission submission, SightingPhoto photo) {
    lifecycle.requireActive(submission.device());
    var row = new Sighting(submission, nextNumber(submission));
    em.persist(row);
    photos.save(row.id(), photo);
    return row.item();
  }

  private int nextNumber(Sighting.Submission submission) {
    var first =
        em.createQuery(
                """
      select s.id from Sighting s
      where s.deviceId=:device and s.submissionDay=:day and s.dailyNumber=1
      """,
                Long.class)
            .setParameter("device", submission.device())
            .setParameter("day", submission.day())
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getSingleResultOrNull();
    if (first == null) return 1;
    var types =
        em.createQuery(
                """
      select s.typeId from Sighting s
      where s.deviceId=:device and (s.submissionDay=:day or s.typeId=:type)
      """,
                String.class)
            .setParameter("device", submission.device())
            .setParameter("day", submission.day())
            .setParameter("type", submission.typeId())
            .getResultList();
    if (types.contains(submission.typeId())) throw SightingError.DUPLICATE.exception();
    if (types.size() >= DAILY_LIMIT) throw SightingError.LIMIT.exception();
    return types.size() + 1;
  }

  Optional<UUID> owner(long id) {
    return Optional.ofNullable(
        em.createQuery("select s.deviceId from Sighting s where s.id=:id", UUID.class)
            .setParameter("id", id)
            .getSingleResultOrNull());
  }

  @Transactional(readOnly = true)
  List<Sighting.Item> mine(UUID device) {
    return em
        .createQuery(
            """
      select s from Sighting s where s.deviceId=:device order by s.submittedAt desc,s.id desc
      """,
            Sighting.class)
        .setParameter("device", device)
        .getResultList()
        .stream()
        .map(Sighting::item)
        .toList();
  }

  List<Sighting.PublicItem> publicItems(UUID device) {
    return em.createQuery(
            """
      select s.id,s.typeId from Sighting s where s.deviceId=:device
      order by s.submittedAt desc,s.id desc
      """,
            Sighting.PublicItem.class)
        .setParameter("device", device)
        .getResultList();
  }

  @Override
  @Transactional(readOnly = true)
  public long approvedBy(UUID device) {
    return em.createQuery("select count(s) from Sighting s where s.deviceId=:device", Long.class)
        .setParameter("device", device)
        .getSingleResult();
  }
}
