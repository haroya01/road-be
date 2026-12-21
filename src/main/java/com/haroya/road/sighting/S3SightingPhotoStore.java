package com.haroya.road.sighting;

import com.haroya.road.storage.api.PhotoIndex;
import com.haroya.road.storage.api.PhotoObjects;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
class S3SightingPhotoStore implements SightingPhotoStore, PhotoIndex {
  @Entity(name = "SightingPhoto")
  @Table(name = "sighting_photos")
  static class Photo {
    @Id private long sighting;

    @Column(nullable = false, length = 128)
    private String fullKey;

    @Column(nullable = false, length = 128)
    private String thumbKey;

    protected Photo() {}

    Photo(long sighting, String path) {
      this.sighting = sighting;
      fullKey = path + "full.jpg";
      thumbKey = path + "thumb.jpg";
    }
  }

  private final EntityManager em;
  private final PhotoObjects objects;

  S3SightingPhotoStore(EntityManager em, PhotoObjects objects) {
    this.objects = objects;
    this.em = em;
  }

  @Override
  public Optional<byte[]> load(long id, Size size) {
    String query =
        switch (size) {
          case THUMB -> "select p.thumbKey from SightingPhoto p where p.sighting=:id";
          case FULL -> "select p.fullKey from SightingPhoto p where p.sighting=:id";
        };
    return Optional.ofNullable(
            em.createQuery(query, String.class).setParameter("id", id).getSingleResultOrNull())
        .flatMap(objects::get);
  }

  @Override
  public void save(long id, SightingPhoto photo) {
    var row = new Photo(id, prefix() + id + "/" + UUID.randomUUID() + "/");
    objects.put(row.fullKey, photo.jpeg);
    objects.put(row.thumbKey, photo.thumbnail);
    em.persist(row);
    em.flush();
  }

  @Override
  public String prefix() {
    return "sightings/";
  }

  @Override
  public List<String> referenced(List<String> keys) {
    return em.createQuery(
            """
            select p.fullKey from SightingPhoto p where p.fullKey in :keys
            union all
            select p.thumbKey from SightingPhoto p where p.thumbKey in :keys
            """,
            String.class)
        .setParameter("keys", keys)
        .getResultList();
  }
}
