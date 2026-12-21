package examples.good.buyer;

import examples.good.seller.api.Catalog;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.LocalDate;

class Buyer {
  LocalDate today(Clock clock) {
    return LocalDate.now(clock);
  }

  void read(EntityManager manager, Catalog catalog) {
    manager.createQuery("select i from Item i");
    catalog.names();
  }
}
