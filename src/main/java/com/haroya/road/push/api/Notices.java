package com.haroya.road.push.api;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface Notices {
  enum State {
    DRAFT,
    SENDING,
    SENT,
    STOPPED
  }

  enum Delivery {
    SENT,
    NO_DEVICE,
    REJECTED,
    UNAVAILABLE
  }

  record Link(String id, String title, String dates) {}

  record Item(
      UUID id,
      String title,
      String body,
      Link link,
      State state,
      LocalDateTime createdAt,
      LocalDateTime startedAt,
      LocalDateTime finishedAt,
      int sent,
      int failed,
      int removed) {}

  boolean ready();

  long subscribers();

  List<Link> links();

  UUID create(String title, String body, String link);

  List<Item> recent();

  Optional<Item> find(UUID id);

  Delivery test(UUID id, String nickname);

  boolean start(UUID id);
}
