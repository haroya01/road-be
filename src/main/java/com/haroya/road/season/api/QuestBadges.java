package com.haroya.road.season.api;

import java.util.List;
import java.util.UUID;

public interface QuestBadges {
  record Badge(String month, String questId, String title) {}

  List<Badge> forDevice(UUID device);
}
