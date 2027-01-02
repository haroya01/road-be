package com.haroya.road.flag;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

interface FlagPhotoStore {
  void save(long flag, byte[] jpeg);

  void replace(long flag, byte[] jpeg);

  Optional<byte[]> forReview(long flag);

  Optional<byte[]> visibleTo(long flag, UUID viewer, Set<UUID> blocked);
}
