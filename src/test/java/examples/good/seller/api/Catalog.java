package examples.good.seller.api;

import examples.good.seller.Item;
import jakarta.persistence.EntityManager;
import java.util.List;

public class Catalog {
  private Item item;
  private EntityManager manager;

  public record Filter(List<? extends String[]> names) {}

  public List<String> names() {
    return List.of(item.toString());
  }
}
