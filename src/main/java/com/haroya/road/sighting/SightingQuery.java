package com.haroya.road.sighting;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.record.api.PublicRecords;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class SightingQuery {
  private final DeviceDirectory devices;
  private final SightingRepository sightings;
  private final PublicRecords records;
  private final BlockList blocks;
  private final SightingPhotoStore photos;

  SightingQuery(
      DeviceDirectory devices,
      SightingRepository sightings,
      PublicRecords records,
      BlockList blocks,
      SightingPhotoStore photos) {
    this.devices = devices;
    this.sightings = sightings;
    this.records = records;
    this.blocks = blocks;
    this.photos = photos;
  }

  List<Sighting.PublicItem> list(CurrentDevice device, String mark) {
    var viewer = new Viewer(device.id(), device.mark());
    var owner =
        devices.visibleProfile(mark, viewer).orElseThrow(SightingError.NOT_FOUND::exception);
    requireAccess(viewer.id(), owner.id());
    return sightings.publicItems(owner.id());
  }

  byte[] photo(UUID viewer, long id, SightingPhotoStore.Size size) {
    UUID owner = sightings.owner(id).orElseThrow(SightingError.NOT_FOUND::exception);
    if (!devices.profileVisible(owner, viewer)) throw SightingError.NOT_FOUND.exception();
    requireAccess(viewer, owner);
    return photos.load(id, size).orElseThrow(SightingError.NOT_FOUND::exception);
  }

  private void requireAccess(UUID viewer, UUID owner) {
    if (!owner.equals(viewer)
        && (records.summary(owner).isEmpty() || blocks.blockedBetween(viewer, owner))) {
      throw SightingError.NOT_FOUND.exception();
    }
  }
}
