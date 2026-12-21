@RoadModule(
    name = "season",
    allowedDependencies = {"device", "record", "moderation"},
    exposedPackages = "com.haroya.road.season.api",
    tables = {
      "season_categories",
      "quests",
      "monthly_scores",
      "all_time_scores",
      "quest_completions",
      "ranking_exclusions",
      "ranking_reports"
    })
package com.haroya.road.season;

import com.haroya.road.common.RoadModule;
