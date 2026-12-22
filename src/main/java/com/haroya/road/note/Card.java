package com.haroya.road.note;

import com.haroya.road.moderation.api.TextPolicy;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "cards")
class Card {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(nullable = false, length = 16)
  private UUID author;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(nullable = false, length = 32)
  private byte[] requestHash;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(nullable = false, length = 32)
  private byte[] fingerprint;

  @Column(nullable = false, length = 16)
  private String kind;

  @Column(nullable = false, length = 100 * TextPolicy.CODE_POINT_LIMIT_MULTIPLIER)
  private String setLabel;

  @Column(length = 32)
  private String stationId;

  @Column(length = 32)
  private String secondStationId;

  @Column(length = 100 * TextPolicy.CODE_POINT_LIMIT_MULTIPLIER)
  private String message;

  @Column(nullable = false)
  private boolean showPhotos;

  @Column(nullable = false)
  private int backPhotoCount;

  @Column(nullable = false)
  private LocalDateTime publishAt;

  @Column(nullable = false)
  private boolean moderationHidden;

  protected Card() {}

  Card(UUID author, CardUpload upload, byte[] requestHash, byte[] fingerprint, Instant publishAt) {
    var meta = upload.meta;
    this.author = author;
    this.requestHash = requestHash;
    this.fingerprint = fingerprint;
    this.kind = meta.kind();
    this.setLabel = meta.setLabel();
    var ids = meta.stationIds();
    this.stationId = ids.isEmpty() ? null : ids.getFirst();
    this.secondStationId = ids.size() == 2 ? ids.getLast() : null;
    this.message = meta.message();
    this.showPhotos = meta.showPhotos();
    this.backPhotoCount = upload.backPhotos.size();
    this.publishAt = LocalDateTime.ofInstant(publishAt, ZoneOffset.UTC);
  }

  long id() {
    return id;
  }

  boolean matches(byte[] value) {
    return Arrays.equals(fingerprint, value);
  }

  record Receipt(long id, String status, Instant publishAt, boolean hidden) {}

  record Publication(long id, LocalDateTime publishAt, boolean moderationHidden) {
    Receipt receipt(Instant now) {
      Instant publication = publishAt.toInstant(ZoneOffset.UTC);
      return new Receipt(
          id, now.isBefore(publication) ? "scheduled" : "published", publication, moderationHidden);
    }
  }

  Receipt receipt(Instant now) {
    return new Publication(id, publishAt, moderationHidden).receipt(now);
  }
}
