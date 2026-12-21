@RoadModule(
    name = "seller",
    allowedDependencies = {},
    exposedPackages = {"examples.good.seller.api"},
    tables = {"items", "order_line", "labels"})
package examples.good.seller;

import com.haroya.road.common.RoadModule;
