@RoadModule(
    name = "buyer",
    allowedDependencies = {"seller"},
    exposedPackages = {"examples.bad.buyer.api"},
    tables = {"orders"})
package examples.bad.buyer;

import com.haroya.road.common.RoadModule;
