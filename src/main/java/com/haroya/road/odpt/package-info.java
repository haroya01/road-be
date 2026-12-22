@RoadModule(
    name = "odpt",
    allowedDependencies = {"find"},
    exposedPackages = "com.haroya.road.odpt.api",
    tables = {
      "odpt_feeds",
      "odpt_delays",
      "odpt_delay_steps",
      "odpt_station_imports",
      "odpt_station_info"
    })
package com.haroya.road.odpt;

import com.haroya.road.common.RoadModule;
