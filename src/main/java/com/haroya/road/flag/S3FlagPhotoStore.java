package com.haroya.road.flag;

import com.haroya.road.storage.api.PhotoIndex;
import com.haroya.road.storage.api.PhotoObjects;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
class S3FlagPhotoStore implements FlagPhotoStore, PhotoIndex {
  @Entity(name = "FlagPhoto")
  @Table(name = "flag_photos")
  static class FlagPhoto {
    @Id private long flag;

    @Column(nullable = false, length = 128)
    private String objectKey;

    protected FlagPhoto() {}

    FlagPhoto(long flag, String objectKey) {
      this.flag = flag;
      this.objectKey = objectKey;
    }
  }

  private final EntityManager em;
  private final PhotoObjects objects;

  S3FlagPhotoStore(EntityManager em, PhotoObjects objects) {
    this.objects = objects;
    this.em = em;
  }

  @Override
  public void save(long flag, byte[] jpeg) {
    em.persist(new FlagPhoto(flag, put(flag, jpeg)));
    em.flush();
  }

  @Override
  public void replace(long flag, byte[] jpeg) {
    var photo = em.find(FlagPhoto.class, flag);
    if (photo == null) {
      if (jpeg != null) save(flag, jpeg);
      return;
    }
    objects.deleteAfterCommit(List.of(photo.objectKey));
    if (jpeg == null) em.remove(photo);
    else photo.objectKey = put(flag, jpeg);
    em.flush();
  }

  private String put(long flag, byte[] jpeg) {
    String key = prefix() + flag + "/" + UUID.randomUUID() + ".jpg";
    objects.put(key, jpeg);
    return key;
  }

  @Override
  public Optional<byte[]> forReview(long flag) {
    return Optional.ofNullable(
            em.createQuery(
                    """
                select p.objectKey from FlagPhoto p join PeopleFlag f on f.id=p.flag
                where p.flag=:flag and f.photoHash is not null and %s
                """
                        .formatted(FlagReceipt.OPENED_REPORT),
                    String.class)
                .setParameter("flag", flag)
                .getSingleResultOrNull())
        .flatMap(objects::get);
  }

  @Override
  public Optional<byte[]> visibleTo(long flag, UUID viewer, Set<UUID> blocked) {
    return Optional.ofNullable(
            em.createQuery(
                    """
              select p.objectKey from FlagPhoto p join PeopleFlag f on f.id=p.flag
              where p.flag=:flag and
              """
                        + Notebooks.VISIBLE,
                    String.class)
                .setParameter("flag", flag)
                .setParameter("viewer", viewer)
                .setParameter("blocked", blocked)
                .getSingleResultOrNull())
        .flatMap(objects::get);
  }

  @Override
  public String prefix() {
    return "flags/";
  }

  @Override
  public List<String> referenced(List<String> keys) {
    return em.createQuery(
            "select p.objectKey from FlagPhoto p where p.objectKey in :keys", String.class)
        .setParameter("keys", keys)
        .getResultList();
  }
}
