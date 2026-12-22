package com.haroya.road.flag.api;

import java.util.Optional;
import java.util.UUID;

public interface FlagReview {
  record Detail(String title, String body, boolean hasPhoto, boolean hidden) {
    public Detail {
      if (body == null) hasPhoto = false;
    }
  }

  Optional<Detail> inspect(long flag);

  Optional<Boolean> lock(long flag);

  Optional<UUID> author(long flag);

  void setHidden(long flag, boolean hidden);

  Optional<byte[]> photo(long flag);
}
