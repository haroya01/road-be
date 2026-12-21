package com.haroya.road.sighting;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
class MysqlSightingPhotoStore implements SightingPhotoStore {
  @Entity(name = "SightingPhoto")
  @Table(name = "sighting_photos")
  static class Photo {
    @Id private long sighting;

    @Lob
    @Column(nullable = false, columnDefinition = "MEDIUMBLOB")
    private byte[] jpeg;

    @Lob
    @Column(nullable = false, columnDefinition = "MEDIUMBLOB")
    private byte[] thumbnail;

    protected Photo() {}

    Photo(long sighting, SightingPhoto photo) {
      this.sighting = sighting;
      jpeg = photo.jpeg;
      thumbnail = photo.thumbnail;
    }
  }

  private final EntityManager em;

  MysqlSightingPhotoStore(EntityManager em) {
    this.em = em;
  }

  @Override
  public Optional<byte[]> load(long id, Size size) {
    String query =
        switch (size) {
          case THUMB -> "select p.thumbnail from SightingPhoto p where p.sighting=:id";
          case FULL -> "select p.jpeg from SightingPhoto p where p.sighting=:id";
        };
    return Optional.ofNullable(
        em.createQuery(query, byte[].class).setParameter("id", id).getSingleResultOrNull());
  }

  @Override
  public void save(long id, SightingPhoto photo) {
    em.persist(new Photo(id, photo));
    em.flush();
  }
}
