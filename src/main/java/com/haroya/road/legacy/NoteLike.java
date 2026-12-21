package com.haroya.road.legacy;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "note_likes")
@IdClass(NoteLike.Pair.class)
class NoteLike {
  record Pair(long noteId, UUID deviceId) {}

  @Id private long noteId;

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID deviceId;

  protected NoteLike() {}
}
