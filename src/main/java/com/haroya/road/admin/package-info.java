@RoadModule(
    name = "admin",
    allowedDependencies = {
      "odpt",
      "moderation",
      "device",
      "community",
      "flag",
      "note",
      "catalog",
      "legacy",
      "push",
      "riders"
    },
    exposedPackages = {},
    tables = {"admin_operator", "admin_credentials", "admin_approvals", "admin_audit"})
package com.haroya.road.admin;

import com.haroya.road.common.RoadModule;
