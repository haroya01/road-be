package com.haroya.road.flag;

import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.flag.FlagHandout.Slot;
import com.haroya.road.moderation.api.BlockList;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class FlagDays {
  private static final Map<Slot, String> FULL = Map.of(Slot.N1, "", Slot.N2, "", Slot.F, "");

  private final FlagHandout handout;
  private final FlagDayRepository repository;
  private final BlockList blocks;
  private final FlagOpenings openings;
  private final TransactionTemplate transaction;
  private final DeviceLifecycle lifecycle;

  FlagDays(
      DeviceLifecycle lifecycle,
      FlagDayRepository repository,
      BlockList blocks,
      FlagOpenings openings,
      PlatformTransactionManager manager)
      throws IOException {
    this.lifecycle = lifecycle;
    this.repository = repository;
    this.blocks = blocks;
    this.openings = openings;
    handout = new FlagHandout(Station.load());
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
  }

  void distribute(Viewer viewer, Instant now, List<Alight> history) {
    if (history.size() > FlagHandout.MAX_HISTORY) throw FlagError.SYNC_ALIGHT.exception();
    var valid = handout.accepted(now, history);
    if (valid.isEmpty()) return;
    try {
      transaction.executeWithoutResult(status -> distributeAndOpen(viewer, now, valid));
    } catch (DataIntegrityViolationException e) {
      if (!(e.getCause() instanceof ConstraintViolationException violation)
          || violation.getErrorCode() != 1062
          || !"flag_days.PRIMARY".equals(violation.getConstraintName())) throw e;
      transaction.executeWithoutResult(status -> distributeAndOpen(viewer, now, valid));
    }
  }

  private void distributeAndOpen(Viewer viewer, Instant now, List<Alight> history) {
    long day = FlagHandout.dayOf(now);
    var id = viewer.id();
    lifecycle.requireActive(id);
    var taken = claimDay(id, day) ? Map.<Slot, String>of() : lockVacancies(id, day);
    var blocked = blocks.hiddenBy(viewer);
    if (taken.size() < Slot.values().length) {
      var recipient = repository.recipient(id, day, blocked);
      var candidates = repository.candidates(recipient);
      for (var pick : handout.pick(day, recipient, history, candidates, taken)) {
        repository.save(id, day, now.toEpochMilli(), pick);
      }
    }
    openings.apply(id, day, blocked, history);
  }

  private Map<Slot, String> lockVacancies(UUID id, long day) {
    var taken = repository.taken(id, day);
    if (taken.size() == Slot.values().length) return taken;
    return repository.lockDay(id, day) ? repository.taken(id, day) : FULL;
  }

  private boolean claimDay(UUID id, long day) {
    var previous = repository.lastDay(id);
    if (previous != null) return previous < day && repository.advance(id, day);
    repository.insertDay(id, day);
    return true;
  }
}
