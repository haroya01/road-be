package com.haroya.road.note;

import java.net.URI;
import java.util.Optional;

interface CardImageStore {
  Optional<URI> presign(long cardId, String role, int position);

  Optional<byte[]> forReview(long cardId, int position);

  void put(long cardId, String role, int position, byte[] jpeg);
}
