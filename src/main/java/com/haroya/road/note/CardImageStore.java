package com.haroya.road.note;

import java.net.URI;
import java.util.Optional;

interface CardImageStore {
  Optional<URI> presign(long cardId, String role, int position);

  void deleteAfterCommit(long cardId);

  void put(long cardId, String role, int position, byte[] jpeg);
}
