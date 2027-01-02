package com.haroya.road.flag;

import com.haroya.road.device.api.DeviceLifecycle;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class FlagRepository {
  private final EntityManager em;
  private final FlagPhotoStore photos;
  private final DeviceLifecycle lifecycle;
  private final int dailyLimit;
  private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");

  FlagRepository(
      DeviceLifecycle lifecycle,
      EntityManager em,
      FlagPhotoStore photos,
      @Value("${flags.daily-station-limit:20}") int dailyLimit) {
    this.lifecycle = lifecycle;
    this.em = em;
    this.photos = photos;
    this.dailyLimit = dailyLimit;
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  PeopleFlag insert(PeopleFlag flag, byte[] jpeg) {
    lifecycle.lockActive(flag.author());
    var previous =
        em.createQuery(
                "select f from PeopleFlag f where f.author=:author and f.requestHash=:requestHash",
                PeopleFlag.class)
            .setParameter("author", flag.author())
            .setParameter("requestHash", flag.requestHash())
            .getSingleResultOrNull();
    if (previous != null) {
      if (!previous.matches(flag)) throw FlagError.CONFLICT.exception();
      return previous;
    }
    var date = flag.createdAt().atOffset(ZoneOffset.UTC).atZoneSameInstant(TOKYO).toLocalDate();
    var start = date.atStartOfDay(TOKYO).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    var stations =
        em.createQuery(
                """
      select distinct f.station from PeopleFlag f where f.author=:author
      and f.createdAt>=:start and f.createdAt<:end
      """,
                String.class)
            .setParameter("author", flag.author())
            .setParameter("start", start)
            .setParameter("end", start.plusDays(1))
            .getResultList();
    if (stations.contains(flag.station())) throw FlagError.DAY.exception();
    if (stations.size() >= dailyLimit) throw FlagError.LIMIT.exception();
    em.persist(flag);
    if (jpeg != null) photos.save(flag.id(), jpeg);
    return flag;
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  PeopleFlag changePhoto(UUID author, long id, byte[] jpeg) {
    lifecycle.requireActive(author);
    var flag =
        em.createQuery(
                """
      select f from PeopleFlag f where f.id=:flag and f.author=:author and f.moderationHidden=false
      """,
                PeopleFlag.class)
            .setParameter("flag", id)
            .setParameter("author", author)
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getSingleResultOrNull();
    if (flag == null) throw FlagError.NOT_FOUND.exception();
    if (reported(id)) throw FlagError.PHOTO_LOCKED.exception();
    if (flag.changePhoto(jpeg)) photos.replace(id, jpeg);
    return flag;
  }

  private boolean reported(long id) {
    return em.createQuery(
                "select f.id from PeopleFlag f where f.id=:flag and " + FlagReceipt.OPENED_REPORT,
                Long.class)
            .setParameter("flag", id)
            .getSingleResultOrNull()
        != null;
  }
}
