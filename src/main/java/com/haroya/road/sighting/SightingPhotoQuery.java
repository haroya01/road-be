package com.haroya.road.sighting;

import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.record.api.PublicRecords;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class SightingPhotoQuery {
  private final SightingRepository sightings;
  private final PublicRecords records;
  private final BlockList blocks;
  private final SightingPhotoStore photos;

  SightingPhotoQuery(
      SightingRepository sightings,
      PublicRecords records,
      BlockList blocks,
      SightingPhotoStore photos) {
    this.sightings = sightings;
    this.records = records;
    this.blocks = blocks;
    this.photos = photos;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  byte[] read(UUID viewer, long id, SightingPhotoStore.Size size) {
    UUID owner = sightings.owner(id).orElseThrow(SightingError.NOT_FOUND::exception);
    if (!owner.equals(viewer)
        && (records.summary(owner).isEmpty() || blocks.blockedBetween(viewer, owner))) {
      throw SightingError.NOT_FOUND.exception();
    }
    return photos.load(id, size).orElseThrow(SightingError.NOT_FOUND::exception);
  }
}
