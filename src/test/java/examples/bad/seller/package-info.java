@RoadModule(
    name = "seller",
    allowedDependencies = {"buyer"},
    exposedPackages = {"examples.bad.seller.api"},
    tables = {"items"})
package examples.bad.seller;

import com.haroya.road.common.RoadModule;
