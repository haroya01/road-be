@RoadModule(
    name = "flag",
    allowedDependencies = {"device", "moderation", "storage"},
    exposedPackages = "com.haroya.road.flag.api",
    tables = {"people_flags", "flag_photos", "flag_days", "flag_receipts", "flag_hides"})
package com.haroya.road.flag;

import com.haroya.road.common.RoadModule;
