package com.haroya.road.device;

import com.haroya.road.device.api.Accounts.Reason;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "suspensions")
class Suspension {
  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID device;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private Reason reason;

  @Column(nullable = false)
  private LocalDateTime createdAt;

  protected Suspension() {}

  Suspension(UUID device, Reason reason, LocalDateTime createdAt) {
    this.device = device;
    this.reason = reason;
    this.createdAt = createdAt;
  }
}

@Entity
@Table(name = "apple_bans")
class AppleBan {
  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 32)
  private byte[] subjectHash;

  @Column(nullable = false)
  private LocalDateTime createdAt;

  protected AppleBan() {}
}
