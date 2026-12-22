package com.haroya.road.push;

import com.haroya.road.push.api.Notices.State;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "push_notices")
class PushNotice {
  @Id
  @Column(length = 36)
  String id;

  @Column(nullable = false, length = 240)
  String title;

  @Column(nullable = false, length = 800)
  String body;

  @Column(length = 80)
  String link;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 8)
  State state;

  LocalDateTime createdAt;
  LocalDateTime startedAt;
  LocalDateTime finishedAt;
  long lastId;
  long maxId;
  int sent;
  int failed;
  int removed;

  protected PushNotice() {}

  PushNotice(UUID id, String title, String body, String link, LocalDateTime now) {
    this.id = id.toString();
    this.title = title;
    this.body = body;
    this.link = link;
    state = State.DRAFT;
    createdAt = now;
  }
}
