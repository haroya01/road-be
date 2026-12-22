package com.haroya.road.device;

import jakarta.persistence.*;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "apple_identities")
class AppleIdentity {
  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 32)
  byte[] subjectHash;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  UUID device;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 32)
  byte[] ticketHash;

  Long expiresAt;

  @Column(length = 4124)
  byte[] ciphertext;

  long authorizedAt;
}
