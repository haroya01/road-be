@RoadModule(
    name = "push",
    allowedDependencies = {"device"},
    exposedPackages = "com.haroya.road.push.api",
    tables = {"push_devices", "push_notices"})
package com.haroya.road.push;

import com.haroya.road.common.RoadModule;
