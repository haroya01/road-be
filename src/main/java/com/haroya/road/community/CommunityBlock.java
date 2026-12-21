package com.haroya.road.community;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "community_blocks")
@IdClass(CommunityBlock.Pair.class)
class CommunityBlock {
  record Pair(UUID blocker, UUID blocked) {}

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID blocker;

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID blocked;

  protected CommunityBlock() {}

  CommunityBlock(UUID blocker, UUID blocked) {
    this.blocker = blocker;
    this.blocked = blocked;
  }
}
