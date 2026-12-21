package com.haroya.road.admin;

import static com.haroya.road.admin.Operator.require;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.CredentialRecord;
import org.springframework.security.web.webauthn.management.UserCredentialRepository;

final class OperatorKeys implements UserCredentialRepository {
  private final EntityManager em;
  private final Operator operator;
  private final Instant now;
  private final boolean creating;
  private AdminCredential loaded;

  OperatorKeys(EntityManager em, Operator operator, Instant now, boolean creating) {
    this.em = em;
    this.operator = operator;
    this.now = now;
    this.creating = creating;
  }

  @Override
  public void save(CredentialRecord record) {
    require(operator.findById(record.getUserEntityUserId()) != null);
    if (creating) {
      require(em.find(AdminCredential.class, record.getCredentialId().getBytes()) == null);
      em.persist(new AdminCredential(operator.generation, record, now));
    } else {
      loaded.update(record, now);
    }
  }

  @Override
  public CredentialRecord findByCredentialId(Bytes id) {
    var records = findByUserId(operator.findByUsername(Operator.NAME).getId());
    if (records.isEmpty()) return null;
    require(records.getFirst().getCredentialId().equals(id));
    return records.getFirst();
  }

  @Override
  public List<CredentialRecord> findByUserId(Bytes id) {
    if (creating || operator.findById(id) == null) return List.of();
    loaded =
        em.createQuery(
                "select k from AdminCredential k where k.generation = :generation",
                AdminCredential.class)
            .setParameter("generation", operator.generation)
            .getSingleResultOrNull();
    return loaded == null ? List.of() : List.of(loaded.record(id));
  }

  void backupState(boolean backedUp) {
    loaded.backupState(backedUp);
  }

  @Override
  public void delete(Bytes id) {
    throw new UnsupportedOperationException();
  }
}
