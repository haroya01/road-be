package com.haroya.road.season;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "quests")
class MonthlyQuest {
  @Id private String id;
  private String seasonMonth;

  @Column(nullable = false)
  private int displayOrder;

  private String title;
  private String note;
  private String kind;
  private String target;
  private Integer amount;

  String month() {
    return seasonMonth;
  }

  Quest definition() {
    return new Quest(id, title, note, kind, target, amount);
  }
}
