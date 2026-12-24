package com.haroya.road.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import org.jspecify.annotations.Nullable;

@Entity
@Table(name = "catalog_cards")
class CatalogEntry {
  @Id
  @Column(length = 32)
  String code;

  @Column(columnDefinition = "text")
  @Nullable String draft;

  @Column(columnDefinition = "text")
  @Nullable String live;

  @Column(nullable = false)
  LocalDateTime changedAt;

  protected CatalogEntry() {}

  CatalogEntry(String code, LocalDateTime changedAt) {
    this.code = code;
    this.changedAt = changedAt;
  }
}
