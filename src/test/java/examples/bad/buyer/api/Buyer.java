package examples.bad.buyer.api;

import examples.bad.seller.Item;
import examples.bad.stranger.Hidden;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "items")
public class Buyer {
  Item item;
  Hidden hidden;
}

@Entity
class Unregistered {}
