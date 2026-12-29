package com.haroya.road.common;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;

public final class DuplicateKey {
  private static final int MYSQL_DUPLICATE_ENTRY = 1062;

  private DuplicateKey() {}

  public static void requireMatch(DataIntegrityViolationException failure, String constraint) {
    if (!matches(failure, constraint)) throw failure;
  }

  public static boolean matches(DataIntegrityViolationException failure, String constraint) {
    return failure.getCause() instanceof ConstraintViolationException violation
        && violation.getErrorCode() == MYSQL_DUPLICATE_ENTRY
        && constraint.equals(violation.getConstraintName());
  }
}
