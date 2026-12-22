package com.haroya.road.note.api;

import java.util.Optional;
import java.util.UUID;

public interface CardReview {
  record Detail(
      String setLabel,
      String message,
      boolean moderationHidden,
      boolean showPhotos,
      int backPhotoCount) {}

  Optional<Detail> inspect(long id);

  Optional<Boolean> lock(long id);

  Optional<UUID> author(long id);

  Optional<byte[]> photo(long id, int position);

  void setHidden(long id, boolean hidden);
}
