package examples.good.seller.api;

import examples.good.seller.Item;
import java.util.List;

public class Catalog {
  private Item item;

  public List<String> names() {
    return List.of(item.toString());
  }
}
