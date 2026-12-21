@RoadModule(
    name = "flag",
    allowedDependencies = {"device", "moderation"},
    exposedPackages = {},
    tables = {"people_flags", "flag_photos"})
package com.haroya.road.flag;

import com.haroya.road.common.RoadModule;
