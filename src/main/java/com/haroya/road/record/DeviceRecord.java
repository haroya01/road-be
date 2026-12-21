package com.haroya.road.record;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.LocalDateTime;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "device_records")
class DeviceRecord {
  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID device;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  private String ridden;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  private String visited;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  private String journeys;

  @Column(name = "updated_at", nullable = false)
  private LocalDateTime updatedAt;

  @Version private Long revision;

  protected DeviceRecord() {}

  DeviceRecord(
      UUID device, String ridden, String visited, String journeys, LocalDateTime updatedAt) {
    this.device = device;
    this.ridden = ridden;
    this.visited = visited;
    this.journeys = journeys;
    this.updatedAt = updatedAt;
  }
}
