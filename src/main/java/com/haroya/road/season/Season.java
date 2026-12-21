package com.haroya.road.season;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

record Season(String month, List<String> categories, List<Quest> quests) {
  private static final Set<String> CATEGORIES =
      Set.of("stations", "distance", "dayLines", "dayDistance", "prefectures");

  private record Objective(String kind, @Nullable String target) {}

  Season {
    if (categories.isEmpty() || !CATEGORIES.containsAll(categories) || quests.size() != 3) {
      throw new IllegalStateException("Invalid season " + month);
    }
    var ids = new HashSet<String>();
    var objectives = new HashSet<Objective>();
    for (var quest : quests) {
      if (!quest.validFor(month)
          || !ids.add(quest.id())
          || !objectives.add(new Objective(quest.kind(), quest.target()))) {
        throw new IllegalStateException("Invalid quest " + quest.id() + " in " + month);
      }
    }
  }
}
