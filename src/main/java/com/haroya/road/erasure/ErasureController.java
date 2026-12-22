package com.haroya.road.erasure;

import com.haroya.road.community.api.PostErasure;
import com.haroya.road.device.api.AppleErasure;
import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.flag.api.FlagErasure;
import com.haroya.road.legacy.api.NoteErasure;
import com.haroya.road.moderation.api.EvidenceArchive;
import com.haroya.road.note.api.CardErasure;
import com.haroya.road.record.api.RecordErasure;
import com.haroya.road.season.api.SeasonErasure;
import com.haroya.road.showcase.api.WinterErasure;
import com.haroya.road.sighting.api.SightingErasure;
import org.springframework.context.event.EventListener;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ErasureController {
  private final AppleErasure apple;
  private final DeviceLifecycle devices;
  private final EvidenceArchive moderation;
  private final NoteErasure legacy;
  private final PostErasure community;
  private final CardErasure note;
  private final FlagErasure flag;
  private final SightingErasure sighting;
  private final SeasonErasure season;
  private final WinterErasure showcase;
  private final RecordErasure record;

  ErasureController(
      DeviceLifecycle devices,
      AppleErasure apple,
      EvidenceArchive moderation,
      NoteErasure legacy,
      PostErasure community,
      CardErasure note,
      FlagErasure flag,
      SightingErasure sighting,
      SeasonErasure season,
      WinterErasure showcase,
      RecordErasure record) {
    this.devices = devices;
    this.apple = apple;
    this.moderation = moderation;
    this.legacy = legacy;
    this.community = community;
    this.note = note;
    this.flag = flag;
    this.sighting = sighting;
    this.season = season;
    this.showcase = showcase;
    this.record = record;
  }

  @EventListener
  public void appleDeleted(AppleErasure.Requested request) {
    remove(request.device());
  }

  @DeleteMapping("/api/me")
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public ResponseEntity<Void> erase(CurrentDevice device) {
    boolean queued = remove(device);
    return ResponseEntity.noContent().header("Apple-Revoke", queued ? "queued" : "manual").build();
  }

  private boolean remove(CurrentDevice device) {
    var id = device.id();
    boolean queued = apple.enqueue(id);
    devices.beginErasure(device);
    record.erase(id);
    legacy.erase(id);
    community.erase(id);
    note.erase(id);
    flag.erase(id);
    sighting.erase(id);
    season.erase(id);
    showcase.erase(id);

    moderation.erase(device);
    devices.remove(id);
    return queued;
  }
}
