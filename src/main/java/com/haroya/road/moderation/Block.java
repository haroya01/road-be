package com.haroya.road.moderation;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "blocks")
@IdClass(Block.Pair.class)
class Block {
  record Pair(UUID blocker, UUID blocked) {}

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID blocker;

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID blocked;

  @Column(nullable = false)
  private LocalDateTime createdAt;

  protected Block() {}

  Block(UUID blocker, UUID blocked, LocalDateTime createdAt) {
    this.blocker = blocker;
    this.blocked = blocked;
    this.createdAt = createdAt;
  }
}
