package com.haroya.road.flag;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
class MysqlFlagPhotoStore implements FlagPhotoStore {
  @Entity(name = "FlagPhoto")
  @Table(name = "flag_photos")
  static class FlagPhoto {
    @Id private long flag;

    @Lob
    @Column(nullable = false, columnDefinition = "MEDIUMBLOB")
    private byte[] jpeg;

    protected FlagPhoto() {}

    FlagPhoto(long flag, byte[] jpeg) {
      this.flag = flag;
      this.jpeg = jpeg;
    }
  }

  private final EntityManager em;

  MysqlFlagPhotoStore(EntityManager em) {
    this.em = em;
  }

  @Override
  public void save(long flag, byte[] jpeg) {
    em.persist(new FlagPhoto(flag, jpeg));
    em.flush();
  }

  @Override
  public Optional<byte[]> forReview(long flag) {
    return Optional.ofNullable(
        em.createQuery(
                """
                select p.jpeg from FlagPhoto p join PeopleFlag f on f.id=p.flag
                where p.flag=:flag and f.photoHash is not null and %s
                """
                    .formatted(FlagReceipt.OPENED_REPORT),
                byte[].class)
            .setParameter("flag", flag)
            .getSingleResultOrNull());
  }

  @Override
  public Optional<byte[]> visibleTo(long flag, UUID viewer, Set<UUID> blocked) {
    return Optional.ofNullable(
        em.createQuery(
                """
              select p.jpeg from FlagPhoto p join PeopleFlag f on f.id=p.flag
              where p.flag=:flag and f.moderationHidden=false and f.author not in :blocked
                and (f.author=:viewer or exists (
                  select 1 from FlagReceipt r where r.viewer=:viewer and r.flag=p.flag
                    and r.openedDay is not null and r.hidden=false
                ))
              """,
                byte[].class)
            .setParameter("flag", flag)
            .setParameter("viewer", viewer)
            .setParameter("blocked", blocked)
            .getSingleResultOrNull());
  }
}
