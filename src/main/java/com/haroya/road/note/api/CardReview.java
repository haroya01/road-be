package com.haroya.road.note.api;

import java.util.Optional;

public interface CardReview {
  record Detail(String setLabel, String message, boolean moderationHidden) {}

  Optional<Detail> inspect(long id);

  Optional<Boolean> lock(long id);

  void setHidden(long id, boolean hidden);
}
