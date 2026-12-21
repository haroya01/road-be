package examples.bad.seller;

import examples.bad.buyer.api.Buyer;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.springframework.data.repository.Repository;

@Entity
@Table(name = "items")
public class Item {
  Buyer buyer;

  public interface Items extends Repository<Item, Long> {}
}
