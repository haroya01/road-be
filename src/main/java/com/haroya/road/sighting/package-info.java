@RoadModule(
    name = "sighting",
    allowedDependencies = {"device", "moderation", "storage", "record"},
    exposedPackages = "com.haroya.road.sighting.api",
    tables = {"sightings", "sighting_photos"})
package com.haroya.road.sighting;

import com.haroya.road.common.RoadModule;
