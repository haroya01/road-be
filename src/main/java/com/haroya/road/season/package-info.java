@RoadModule(
    name = "season",
    allowedDependencies = {"device", "record"},
    exposedPackages = {},
    tables = {
      "season_categories",
      "quests",
      "monthly_scores",
      "all_time_scores",
      "quest_completions"
    })
package com.haroya.road.season;

import com.haroya.road.common.RoadModule;
