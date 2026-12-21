package com.haroya.road.profile;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.record.api.PublicRecords;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class ProfileQuery {
  private final DeviceDirectory devices;
  private final BlockList blocks;
  private final PublicRecords records;

  ProfileQuery(DeviceDirectory devices, BlockList blocks, PublicRecords records) {
    this.devices = devices;
    this.blocks = blocks;
    this.records = records;
  }

  record Me(String nickname, String mark, boolean recordPublic, Instant recordUpdatedAt) {}

  record Person(String mark, String nickname, boolean mine, PublicRecords.Content record) {}

  Me me(CurrentDevice device) {
    var summary = records.summary(device.id());
    return new Me(
        device.nickname(),
        device.mark(),
        summary.isPresent(),
        summary.map(PublicRecords.Summary::updatedAt).orElse(null));
  }

  Person person(Viewer viewer, String mark) {
    var author =
        devices
            .byMark(mark)
            .filter(candidate -> candidate.mark().equals(mark))
            .filter(candidate -> !blocks.hiddenBy(viewer).contains(candidate.id()))
            .orElseThrow(ProfileError.NOT_FOUND::exception);
    return new Person(
        author.mark(),
        author.nickname(),
        author.id().equals(viewer.id()),
        records.content(author.id()).orElse(null));
  }
}
