package com.haroya.road.sighting;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import org.springframework.stereotype.Repository;

@Repository
class MysqlSightingPhotoStore implements SightingPhotoStore {
  @Entity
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
  public void save(long id, SightingPhoto photo) {
    em.persist(new Photo(id, photo));
    em.flush();
  }
}
