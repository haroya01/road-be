@RoadModule(
    name = "moderation",
    allowedDependencies = "device",
    exposedPackages = "com.haroya.road.moderation.api",
    tables = {"reports", "blocks"})
package com.haroya.road.moderation;

import com.haroya.road.common.RoadModule;
