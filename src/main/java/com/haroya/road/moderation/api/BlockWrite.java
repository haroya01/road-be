package com.haroya.road.moderation.api;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;

public final class BlockWrite {
  private BlockWrite() {}

  public static void put(String pairConstraint, Runnable write) {
    try {
      write.run();
    } catch (DataIntegrityViolationException e) {
      if (!(e.getCause() instanceof ConstraintViolationException violation)
          || violation.getErrorCode() != 1062
          || !pairConstraint.equals(violation.getConstraintName())) throw e;
    }
  }
}
