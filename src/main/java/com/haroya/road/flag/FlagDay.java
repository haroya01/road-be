package com.haroya.road.flag;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "flag_days")
class FlagDay {
  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID viewer;

  @Column(nullable = false)
  private long lastDay;

  protected FlagDay() {}

  FlagDay(UUID viewer, long lastDay) {
    this.viewer = viewer;
    this.lastDay = lastDay;
  }
}
