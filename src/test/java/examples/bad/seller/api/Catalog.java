package examples.bad.seller.api;

import examples.bad.seller.Item;
import java.util.List;
import org.springframework.data.domain.Page;

public class Catalog {
  public Catalog(Item.Items items) {}

  public List<? extends Item[]> list() {
    return List.of();
  }

  public Page<String> page;

  public void save(Item item) {}
}
