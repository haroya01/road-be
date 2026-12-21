package com.haroya.road.season;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "all_time_scores")
class AllTimeScore {

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID device;

  @Column(nullable = false)
  private int allTimeStations;

  protected AllTimeScore() {}

  AllTimeScore(UUID device, int allTimeStations) {
    this.device = device;
    this.allTimeStations = allTimeStations;
  }
}
