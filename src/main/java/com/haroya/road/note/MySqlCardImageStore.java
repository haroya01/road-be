package com.haroya.road.note;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import org.springframework.stereotype.Repository;

@Repository
class MySqlCardImageStore implements CardImageStore {
  private final EntityManager em;

  MySqlCardImageStore(EntityManager em) {
    this.em = em;
  }

  @Override
  public void put(long cardId, String role, int position, byte[] jpeg) {
    em.persist(new StoredImage(cardId, role, position, jpeg));
  }

  @Entity
  @Table(name = "card_images")
  @IdClass(StoredImage.Key.class)
  static class StoredImage {
    record Key(long cardId, String role, int position) {}

    @Id private long cardId;

    @Id
    @Column(length = 8)
    private String role;

    @Id private int position;

    @Lob
    @Column(nullable = false, columnDefinition = "MEDIUMBLOB")
    private byte[] jpeg;

    protected StoredImage() {}

    StoredImage(long cardId, String role, int position, byte[] jpeg) {
      this.cardId = cardId;
      this.role = role;
      this.position = position;
      this.jpeg = jpeg;
    }
  }
}
