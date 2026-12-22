package com.haroya.road.flag;

import com.haroya.road.moderation.api.TextPolicy;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "people_flags")
class PeopleFlag {
  static final int MAX_TITLE_GRAPHEMES = 60;
  static final int MAX_BODY_GRAPHEMES = 280;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private long id;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16, nullable = false)
  private UUID author;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 32, nullable = false)
  private byte[] requestHash;

  @Column(length = 32, nullable = false)
  private String station;

  @Column(length = MAX_TITLE_GRAPHEMES * TextPolicy.CODE_POINT_LIMIT_MULTIPLIER, nullable = false)
  private String title;

  @Column(length = MAX_BODY_GRAPHEMES * TextPolicy.CODE_POINT_LIMIT_MULTIPLIER, nullable = false)
  private String body;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 32)
  private byte[] photoHash;

  @Column(nullable = false)
  private LocalDateTime createdAt;

  @Column(nullable = false)
  private boolean moderationHidden;

  protected PeopleFlag() {}

  PeopleFlag(
      UUID author,
      UUID requestId,
      String station,
      String title,
      String body,
      byte[] jpeg,
      Instant now) {
    this.author = author;
    this.requestHash = digest((author + ":" + requestId).getBytes(StandardCharsets.US_ASCII));
    this.station = station;
    this.title = title;
    this.body = body;
    this.createdAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
    this.photoHash = jpeg == null ? null : digest(jpeg);
  }

  private static byte[] digest(byte[] bytes) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  byte[] requestHash() {
    return requestHash.clone();
  }

  UUID author() {
    return author;
  }

  long id() {
    return id;
  }

  boolean matches(PeopleFlag other) {
    return station.equals(other.station)
        && title.equals(other.title)
        && body.equals(other.body)
        && Arrays.equals(photoHash, other.photoHash);
  }

  record Content(String body, String nickname, boolean hasPhoto) {}

  record Planted(long id, String station, String title, Content content, List<Integer> openings) {}

  Planted planted(String nickname) {
    return planted(nickname, List.of());
  }

  Planted planted(String nickname, List<Integer> openings) {
    if (moderationHidden) throw FlagError.NOT_FOUND.exception();
    return new Planted(
        id, station, title, new Content(body, nickname, photoHash != null), openings);
  }
}
