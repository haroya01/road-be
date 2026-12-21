package com.haroya.road.sighting;

import java.util.Optional;

interface SightingPhotoStore {
  enum Size {
    THUMB,
    FULL
  }

  Optional<byte[]> load(long id, Size size);

  void save(long id, SightingPhoto photo);
}
