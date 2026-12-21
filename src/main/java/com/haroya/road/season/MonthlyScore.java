package com.haroya.road.season;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "monthly_scores")
@IdClass(MonthlyScore.Key.class)
class MonthlyScore {
  record Key(UUID device, String seasonMonth) {}

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID device;

  @Id private String seasonMonth;

  @Column(precision = 7, scale = 1, nullable = false)
  private BigDecimal distance;

  @Column(nullable = false)
  private int stations;

  @Column(precision = 5, scale = 1, nullable = false)
  private BigDecimal dayDistance;

  @Column(nullable = false)
  private int dayLines;

  @Column(nullable = false)
  private int prefectures;

  @Column(nullable = false)
  private boolean visible;

  @Column(nullable = false)
  private int completedCount;

  protected MonthlyScore() {}

  MonthlyScore(UUID device, ScoreUpload upload) {
    this.device = device;
    seasonMonth = upload.month().toString();
    replace(upload);
  }

  void replace(ScoreUpload upload) {
    if (upload.completedQuests() != null) completedCount = upload.completedQuests().size();
    distance = upload.distance();
    stations = upload.stations();
    dayDistance = upload.dayDistance();
    dayLines = upload.dayLines();
    prefectures = upload.prefectures();
    visible = true;
  }
}
