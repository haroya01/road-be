package com.haroya.road.device;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.LocalDateTime;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Persistable;

@Entity
@Table(name = "devices")
public class Device implements Persistable<UUID> {
  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID id;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(name = "token_hash", nullable = false, length = 32, updatable = false)
  private byte[] tokenHash;

  @Column(nullable = false, length = 12)
  private String nickname;

  @Column(name = "nickname_key", nullable = false)
  private String nicknameKey;

  @JdbcTypeCode(SqlTypes.CHAR)
  @Column(nullable = false, length = 16, updatable = false)
  private String mark;

  @Column(name = "created_at", nullable = false, updatable = false)
  private LocalDateTime createdAt;

  @Column(name = "renamed_at")
  private LocalDateTime renamedAt;

  @Column(name = "moderation_hidden", nullable = false, insertable = false)
  private boolean moderationHidden;

  @Transient private boolean isNew = true;

  protected Device() {}

  Device(UUID id, byte[] tokenHash, Nickname name, String mark, LocalDateTime createdAt) {
    this.id = id;
    this.tokenHash = tokenHash;
    this.nickname = name.value();
    this.nicknameKey = name.key();
    this.mark = mark;
    this.createdAt = createdAt;
  }

  @Override
  public UUID getId() {
    return id;
  }

  @Override
  public boolean isNew() {
    return isNew;
  }

  @PostPersist
  @PostLoad
  void markPersisted() {
    isNew = false;
  }
}
