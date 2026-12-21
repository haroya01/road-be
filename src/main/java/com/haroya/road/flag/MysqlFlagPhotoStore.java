package com.haroya.road.flag;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import org.springframework.stereotype.Repository;

@Repository
class MysqlFlagPhotoStore implements FlagPhotoStore {
  @Entity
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
}
