package com.haroya.road.community.api;

import java.time.Instant;
import java.util.Optional;

public interface PostReview {
  record Detail(String body, String status, boolean reply, Instant expiresAt, boolean hidden) {}

  Optional<Detail> inspect(long id);

  Optional<Detail> lock(long id);

  void setHidden(long id, boolean hidden);
}
