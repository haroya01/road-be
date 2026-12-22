package com.haroya.road.note;

import java.net.URI;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface CardImageStore {
  Optional<URI> presign(long cardId, String role, int position);

  record Photo(long card, String role, int position, URI url) {}

  List<Photo> ownedBy(UUID author, Collection<Long> cards);

  Optional<byte[]> forReview(long cardId, int position);

  void put(long cardId, String role, int position, byte[] jpeg);
}
