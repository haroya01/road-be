@RoadModule(
    name = "community",
    allowedDependencies = {"device", "moderation"},
    exposedPackages = {},
    tables = {"community_posts", "community_blocks"})
package com.haroya.road.community;

import com.haroya.road.common.RoadModule;
