@RoadModule(
    name = "moderation",
    allowedDependencies = {"device", "storage"},
    exposedPackages = "com.haroya.road.moderation.api",
    tables = {"reports", "blocks", "moderation_cases", "moderation_decisions", "case_evidence"})
package com.haroya.road.moderation;

import com.haroya.road.common.RoadModule;
