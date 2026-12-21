package com.haroya.road.flag;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class FlagDays {
  private final FlagHandout handout;
  private final FlagDayRepository repository;
  private final BlockList blocks;
  private final TransactionTemplate transaction;

  FlagDays(FlagDayRepository repository, BlockList blocks, PlatformTransactionManager manager)
      throws IOException {
    this.repository = repository;
    this.blocks = blocks;
    handout = new FlagHandout(Station.load());
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
  }

  void distribute(Viewer viewer, Instant now, List<Alight> history) {
    if (history.isEmpty()) return;
    if (handout.validate(now, history) != Alight.Validation.VALID) {
      throw ApiException.badRequest("alight");
    }
    try {
      transaction.executeWithoutResult(status -> allocate(viewer, now, history));
    } catch (DataIntegrityViolationException e) {
      if (!(e.getCause() instanceof ConstraintViolationException violation)
          || violation.getErrorCode() != 1062
          || !"flag_days.PRIMARY".equals(violation.getConstraintName())) throw e;
      transaction.executeWithoutResult(status -> allocate(viewer, now, history));
    }
  }

  private void allocate(Viewer viewer, Instant now, List<Alight> history) {
    long day = FlagHandout.dayOf(now);
    var id = viewer.id();
    var previous = repository.lastDay(id);
    if (previous == null) {
      repository.insertDay(id, day);
    } else if (previous >= day || !repository.advance(id, day)) {
      return;
    }
    var recipient = repository.recipient(id, day, blocks.hiddenBy(viewer));
    var candidates = repository.candidates(recipient);
    for (var pick : handout.pick(day, recipient, history, candidates)) {
      repository.save(new FlagReceipt(id, day, now.toEpochMilli(), pick));
    }
  }
}
