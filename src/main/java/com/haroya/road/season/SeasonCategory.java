package com.haroya.road.season;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

@Entity
@Table(name = "season_categories")
@IdClass(SeasonCategory.Key.class)
class SeasonCategory {
  record Key(String seasonMonth, String category) {}

  @Id private String seasonMonth;
  @Id private String category;

  @Column(nullable = false)
  private int displayOrder;

  String month() {
    return seasonMonth;
  }

  String category() {
    return category;
  }
}
