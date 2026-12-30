package com.haroya.road.device.api;

import com.haroya.road.common.ApiException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class DeviceLifecycle {
  private final EntityManager em;

  DeviceLifecycle(EntityManager em) {
    this.em = em;
  }

  public void requireActive(UUID id) {
    requireActive(id, LockModeType.PESSIMISTIC_READ);
  }

  public void lockActive(UUID id) {
    requireActive(id, LockModeType.PESSIMISTIC_WRITE);
  }

  private void requireActive(UUID id, LockModeType mode) {
    if (em.createQuery("select d.id from Device d where d.id=:id", UUID.class)
            .setParameter("id", id)
            .setLockMode(mode)
            .getSingleResultOrNull()
        == null) throw ApiException.unauthorized();
  }

  public Optional<UUID> lockTarget(CurrentDevice actor, String mark) {
    return pair(actor, mark, LockModeType.PESSIMISTIC_READ);
  }

  public Optional<UUID> lockProfileForReport(CurrentDevice actor, String mark) {
    if (!mark.matches("[0-9a-f]{16}")) return Optional.empty();
    return pair(actor, mark, LockModeType.PESSIMISTIC_WRITE);
  }

  public boolean lockAuthor(CurrentDevice actor, UUID author) {
    String mark =
        em.createQuery("select d.mark from Device d where d.id=:author", String.class)
            .setParameter("author", author)
            .getSingleResultOrNull();
    return mark != null && lockTarget(actor, mark).filter(author::equals).isPresent();
  }

  private Optional<UUID> pair(CurrentDevice actor, String mark, LockModeType mode) {
    var pair =
        em.createQuery(
                "select d.id,d.mark from Device d where d.mark in :marks order by d.mark",
                Viewer.class)
            .setParameter("marks", List.of(actor.mark(), mark))
            .setLockMode(mode)
            .getResultList();
    if (pair.stream().noneMatch(d -> d.id().equals(actor.id()))) throw ApiException.unauthorized();
    return pair.stream()
        .filter(d -> d.mark().equals(mark) && !d.id().equals(actor.id()))
        .map(Viewer::id)
        .findFirst();
  }

  public void beginErasure(CurrentDevice device) {
    var id =
        em.createQuery("select d.id from Device d where d.mark=:mark", UUID.class)
            .setParameter("mark", device.mark())
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getSingleResultOrNull();
    if (!device.id().equals(id)) throw ApiException.unauthorized();
  }

  public void remove(UUID id) {
    em.createQuery("delete from Device where id=:id").setParameter("id", id).executeUpdate();
  }
}
