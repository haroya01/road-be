package com.haroya.road.legacy;

import com.haroya.road.device.api.DeviceDirectory.Author;
import com.haroya.road.legacy.api.NoteReview;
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
@Table(name = "notes")
class Note {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16, nullable = false)
  private UUID deviceId;

  private Long parentId;

  @Column(length = 32)
  private String stationId;

  @Column(length = 16, nullable = false)
  private String category;

  @Column(length = 32)
  private String lineId;

  @Column(length = 2800, nullable = false)
  private String body;

  private Instant createdAt;

  private boolean moderationHidden;

  protected Note() {}

  void requirePublic() {
    if (moderationHidden) throw NoteError.NOT_FOUND.exception();
  }

  void setHidden(boolean hidden) {
    moderationHidden = hidden;
  }

  NoteReview.Detail detail() {
    return new NoteReview.Detail(body, parentId != null, moderationHidden);
  }

  Note reply(UUID author, String text, Instant now) {
    var reply = new Note();
    reply.deviceId = author;
    reply.parentId = id;
    reply.stationId = stationId;
    reply.category = category;
    reply.body = text;
    reply.createdAt = now;
    return reply;
  }

  long id() {
    return id;
  }

  UUID deviceId() {
    return deviceId;
  }

  record Item(
      long id,
      String stationId,
      Long parentId,
      String category,
      String line,
      String body,
      String nickname,
      String author,
      Instant createdAt,
      long likes,
      boolean liked,
      long replies,
      boolean mine) {}

  Item item(Author author, UUID viewer, NoteQuery.Likes likes, long replies) {
    return new Item(
        id,
        stationId,
        parentId,
        category,
        lineId,
        body,
        author.nickname(),
        author.mark(),
        createdAt,
        likes == null ? 0 : likes.total(),
        likes != null && likes.mine() > 0,
        replies,
        deviceId.equals(viewer));
  }
}
