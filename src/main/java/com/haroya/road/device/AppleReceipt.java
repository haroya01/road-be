package com.haroya.road.device;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "apple_receipts")
class AppleReceipt {
  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 32)
  byte[] eventHash;

  long expiresAt;

  protected AppleReceipt() {}

  AppleReceipt(byte[] eventHash, long expiresAt) {
    this.eventHash = eventHash;
    this.expiresAt = expiresAt;
  }
}
