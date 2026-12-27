package com.haroya.road.community;

import com.haroya.road.moderation.api.TextPolicy;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "community_posts")
class CommunityPost {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16, nullable = false)
  private UUID deviceId;

  @Column(nullable = false)
  private long postNumber;

  private Long parentId;

  @Column(length = 32, nullable = false)
  private String lineId;

  @Column(length = 8, nullable = false)
  private String kind;

  @Column(length = 8)
  private String status;

  @Column(length = 200 * TextPolicy.CODE_POINT_LIMIT_MULTIPLIER, nullable = false)
  private String body;

  private Instant createdAt;
  private Instant expiresAt;
  private boolean moderationHidden;

  protected CommunityPost() {}

  CommunityPost(UUID author, long number, CommunityDraft draft, CommunityPost parent, Instant now) {
    deviceId = author;
    postNumber = number;
    parentId = parent == null ? null : parent.id;
    lineId = parent == null ? draft.line() : parent.lineId;
    kind = draft.kind();
    status = draft.status();
    body = draft.body();
    createdAt = now;
    expiresAt = parent == null ? now.plus(CommunityDraft.WINDOW) : parent.expiresAt;
  }

  UUID author() {
    return deviceId;
  }

  long id() {
    return id;
  }

  void hide() {
    moderationHidden = true;
  }

  void requireVisible(Instant now) {
    requireActive(now);
    if (moderationHidden) throw CommunityError.NOT_FOUND.exception();
  }

  void requireActive(Instant now) {
    if (createdAt.isAfter(now) || !expiresAt.isAfter(now)) {
      throw CommunityError.NOT_FOUND.exception();
    }
  }

  boolean acceptsAgreements() {
    return "service".equals(kind);
  }

  boolean acceptsReplies() {
    return parentId == null && "murmur".equals(kind);
  }

  void requireService(Instant now) {
    requireVisible(now);
    if (!acceptsAgreements()) throw CommunityError.FORBIDDEN.exception();
  }

  void requireThread(CommunityDraft draft) {
    if (!acceptsReplies() || !kind.equals(draft.kind()) || !lineId.equals(draft.line())) {
      throw CommunityError.THREAD.exception();
    }
  }

  record Item(
      long id,
      Long parentId,
      String line,
      String kind,
      String source,
      String status,
      String body,
      Instant createdAt,
      Instant expiresAt,
      long agreements,
      boolean agreed,
      long replies,
      boolean mine,
      boolean originalPoster) {}

  Item published(CommunityPost parent) {
    return item(deviceId, parent == null ? null : parent.author(), null, 0);
  }

  Item item(UUID viewer, UUID original, CommunityQuery.Agreements tally, long replies) {
    return new Item(
        id,
        parentId,
        lineId,
        kind,
        "user",
        status,
        body,
        createdAt,
        expiresAt,
        tally == null ? 0 : tally.agreements(),
        tally != null && tally.agreed(),
        replies,
        deviceId.equals(viewer),
        deviceId.equals(original));
  }
}
