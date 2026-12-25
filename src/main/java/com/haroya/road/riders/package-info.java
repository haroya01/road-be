@RoadModule(
    name = "riders",
    allowedDependencies = {"find", "device", "storage", "odpt"},
    exposedPackages = "com.haroya.road.riders.api",
    tables = {
      "observed_tickets",
      "observed_grants",
      "observed_times",
      "observed_runs",
      "observed_keys",
      "observed_spent",
      "observed_minutes",
      "observed_tallies",
      "surveyors",
      "survey_rides",
      "survey_stops",
      "open_lines",
      "published_times",
      "survey_edits",
      "handled_recordings"
    })
package com.haroya.road.riders;

import com.haroya.road.common.RoadModule;
