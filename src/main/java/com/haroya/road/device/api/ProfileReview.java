package com.haroya.road.device.api;

import java.util.Optional;

public interface ProfileReview {
  record Profile(String mark, String nickname, boolean moderationHidden) {}

  Optional<Profile> inspect(String mark);

  Optional<Profile> lock(String mark);

  void setHidden(String mark, boolean hidden);
}
