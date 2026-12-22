package com.haroya.road.legacy.api;

import java.util.Optional;
import java.util.UUID;

public interface NoteReview {
  record Detail(String body, boolean reply, boolean hidden) {}

  Optional<Detail> inspect(long id);

  Optional<Detail> lock(long id);

  Optional<UUID> author(long id);

  void setHidden(long id, boolean hidden);
}
