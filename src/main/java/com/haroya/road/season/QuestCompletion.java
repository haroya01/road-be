package com.haroya.road.season;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "quest_completions")
@IdClass(QuestCompletion.Key.class)
class QuestCompletion {
  record Key(UUID device, String seasonMonth, String questId) {}

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID device;

  @Id private String seasonMonth;
  @Id private String questId;

  protected QuestCompletion() {}

  QuestCompletion(UUID device, String seasonMonth, String questId) {
    this.device = device;
    this.seasonMonth = seasonMonth;
    this.questId = questId;
  }
}
