@RoadModule(
    name = "riders",
    allowedDependencies = {"find"},
    exposedPackages = {},
    tables = {"observed_tickets", "observed_grants", "observed_times", "observed_runs"})
package com.haroya.road.riders;

import com.haroya.road.common.RoadModule;
