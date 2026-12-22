@RoadModule(
    name = "legacy",
    allowedDependencies = {"device", "moderation"},
    exposedPackages = "com.haroya.road.legacy.api",
    tables = {"notes", "note_likes"})
package com.haroya.road.legacy;

import com.haroya.road.common.RoadModule;
