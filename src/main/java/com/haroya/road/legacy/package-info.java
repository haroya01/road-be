@RoadModule(
    name = "legacy",
    allowedDependencies = {"device", "moderation"},
    exposedPackages = {},
    tables = {"notes", "note_likes"})
package com.haroya.road.legacy;

import com.haroya.road.common.RoadModule;
