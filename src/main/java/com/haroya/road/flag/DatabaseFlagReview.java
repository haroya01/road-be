package com.haroya.road.flag;

import com.haroya.road.flag.api.FlagReview;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
class DatabaseFlagReview implements FlagReview {
  private final EntityManager em;
  private final FlagPhotoStore photos;

  DatabaseFlagReview(EntityManager em, FlagPhotoStore photos) {
    this.em = em;
    this.photos = photos;
  }

  @Override
  public Optional<Detail> inspect(long flag) {
    return Optional.ofNullable(
        em.createQuery(
                """
                select f.title, case when %s then f.body end, f.photoHash is not null,
                       f.moderationHidden
                from PeopleFlag f where f.id=:flag
                """
                    .formatted(FlagReceipt.OPENED_REPORT),
                Detail.class)
            .setParameter("flag", flag)
            .getSingleResultOrNull());
  }

  @Override
  public Optional<Boolean> lock(long flag) {
    return Optional.ofNullable(
        em.createQuery(
                "select f.moderationHidden from PeopleFlag f where f.id=:flag", Boolean.class)
            .setParameter("flag", flag)
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getSingleResultOrNull());
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<UUID> author(long flag) {
    return Optional.ofNullable(
        em.createQuery("select f.author from PeopleFlag f where f.id=:flag", UUID.class)
            .setParameter("flag", flag)
            .getSingleResultOrNull());
  }

  @Override
  public void setHidden(long flag, boolean hidden) {
    int changed =
        em.createQuery("update PeopleFlag f set f.moderationHidden=:hidden where f.id=:flag")
            .setParameter("flag", flag)
            .setParameter("hidden", hidden)
            .executeUpdate();
    if (changed == 0) throw FlagError.NOT_FOUND.exception();
  }

  @Override
  public Optional<byte[]> photo(long flag) {
    return photos.forReview(flag);
  }
}
