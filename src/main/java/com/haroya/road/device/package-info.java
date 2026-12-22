@RoadModule(
    name = "device",
    allowedDependencies = {},
    exposedPackages = "com.haroya.road.device.api",
    tables = {
      "devices",
      "suspensions",
      "apple_bans",
      "apple_identities",
      "apple_revocations",
      "apple_receipts"
    })
package com.haroya.road.device;

import com.haroya.road.common.RoadModule;
