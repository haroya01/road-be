package examples.bad.seller.api;

import examples.bad.seller.Item;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Query;
import jakarta.persistence.criteria.Predicate;
import java.util.List;
import org.springframework.data.domain.Page;

public class Catalog {
  public Catalog(Item.Items items) {}

  public Catalog(EntityManagerFactory factory) {}

  public List<? extends Item[]> list() {
    return List.of();
  }

  public Page<String> page;

  public void save(Item item) {}

  public EntityManager manager() {
    return null;
  }

  public void lock(LockModeType mode) {}

  public Query[] queries;

  public record Filter(List<? extends Predicate[]> predicates) {}
}
