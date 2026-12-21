package com.haroya.road.note;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "card_likes")
@IdClass(CardLike.Pair.class)
class CardLike {
  record Pair(long cardId, UUID deviceId) {}

  @Id private long cardId;

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID deviceId;

  protected CardLike() {}

  CardLike(long cardId, UUID deviceId) {
    this.cardId = cardId;
    this.deviceId = deviceId;
  }
}
