package com.haroya.road.profile;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.record.api.PublicRecords;
import com.haroya.road.riders.api.Surveyors;
import com.haroya.road.season.api.QuestBadges;
import com.haroya.road.showcase.api.PublicCards;
import com.haroya.road.sighting.api.SightingCounts;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class ProfileQuery {
  private final DeviceDirectory devices;
  private final BlockList blocks;
  private final PublicRecords records;
  private final QuestBadges badges;
  private final PublicCards cards;
  private final SightingCounts sightings;
  private final Surveyors surveyors;

  ProfileQuery(
      DeviceDirectory devices,
      BlockList blocks,
      PublicRecords records,
      QuestBadges badges,
      PublicCards cards,
      SightingCounts sightings,
      Surveyors surveyors) {
    this.surveyors = surveyors;
    this.devices = devices;
    this.blocks = blocks;
    this.records = records;
    this.badges = badges;
    this.cards = cards;
    this.sightings = sightings;
  }

  record Me(
      String nickname,
      String mark,
      boolean recordPublic,
      Instant recordUpdatedAt,
      @JsonInclude(JsonInclude.Include.NON_NULL) Boolean surveyor) {}

  record Person(
      String mark,
      String nickname,
      boolean mine,
      PublicRecords.Content record,
      @JsonInclude(JsonInclude.Include.NON_EMPTY) List<QuestBadges.Badge> badges,
      @JsonInclude(JsonInclude.Include.NON_NULL) PublicCards.Cover cards,
      @JsonInclude(JsonInclude.Include.NON_NULL) Long sightings) {}

  Me me(CurrentDevice device) {
    var summary = records.summary(device.id());
    return new Me(
        device.nickname(),
        device.mark(),
        summary.isPresent(),
        summary.map(PublicRecords.Summary::updatedAt).orElse(null),
        surveyors.contains(device.id()) ? true : null);
  }

  Person person(Viewer viewer, String mark) {
    var author =
        devices
            .visibleProfile(mark, viewer)
            .filter(candidate -> !blocks.hiddenBy(viewer).contains(candidate.id()))
            .orElseThrow(ProfileError.NOT_FOUND::exception);
    var id = author.id();
    boolean mine = id.equals(viewer.id());
    var record = records.content(id);
    if (record.isEmpty()) {
      return new Person(author.mark(), author.nickname(), mine, null, List.of(), null, null);
    }
    var earned = badges.forDevice(id);
    var cover = cards.forDevice(id);
    long approved = sightings.approvedBy(id);
    return new Person(
        author.mark(),
        author.nickname(),
        mine,
        record.get(),
        earned,
        cover.orElse(null),
        approved > 0 ? approved : null);
  }
}
