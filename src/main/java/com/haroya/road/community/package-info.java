@RoadModule(
    name = "community",
    allowedDependencies = {"device", "moderation"},
    exposedPackages = {},
    tables = {
      "community_posts",
      "community_blocks",
      "community_agreements",
      "community_official_agreements"
    })
package com.haroya.road.community;

import com.haroya.road.common.RoadModule;
