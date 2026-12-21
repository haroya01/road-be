@RoadModule(
    name = "note",
    allowedDependencies = {"device", "moderation", "storage"},
    exposedPackages = {},
    tables = {"cards", "card_images", "card_likes"})
package com.haroya.road.note;

import com.haroya.road.common.RoadModule;
