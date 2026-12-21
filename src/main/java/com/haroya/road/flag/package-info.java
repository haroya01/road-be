@RoadModule(
    name = "flag",
    allowedDependencies = {"device", "moderation"},
    exposedPackages = {},
    tables = {"people_flags", "flag_photos", "flag_days", "flag_receipts"})
package com.haroya.road.flag;

import com.haroya.road.common.RoadModule;
