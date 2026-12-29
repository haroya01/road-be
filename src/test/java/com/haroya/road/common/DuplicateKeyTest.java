package com.haroya.road.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class DuplicateKeyTest {
  private static final String CONSTRAINT = "cards.cards_request";

  @Test
  void matchesOnlyTheNamedDuplicateEntry() {
    var failure = violation(1062, CONSTRAINT);
    assertThat(DuplicateKey.matches(failure, CONSTRAINT)).isTrue();
    assertThat(DuplicateKey.matches(failure, "cards_request")).isFalse();
    assertThat(DuplicateKey.matches(failure, "other.cards_request")).isFalse();
    assertThat(DuplicateKey.matches(violation(1062, null), CONSTRAINT)).isFalse();
    assertThat(DuplicateKey.matches(violation(1452, CONSTRAINT), CONSTRAINT)).isFalse();
  }

  @Test
  void unrelatedFailuresPropagateUnchanged() {
    var unrelated = violation(1062, "other.PRIMARY");
    assertThatThrownBy(() -> DuplicateKey.requireMatch(unrelated, CONSTRAINT)).isSameAs(unrelated);
    var foreignKey = violation(1452, CONSTRAINT);
    assertThatThrownBy(() -> DuplicateKey.requireMatch(foreignKey, CONSTRAINT))
        .isSameAs(foreignKey);
  }

  @Test
  void aSqlErrorOrMessageAloneDoesNotIdentifyAConstraint() {
    var sql = new SQLException(CONSTRAINT, "23000", 1062);
    assertThat(
            DuplicateKey.matches(new DataIntegrityViolationException(CONSTRAINT, sql), CONSTRAINT))
        .isFalse();
    assertThat(DuplicateKey.matches(new DataIntegrityViolationException(CONSTRAINT), CONSTRAINT))
        .isFalse();
  }

  private static DataIntegrityViolationException violation(int code, String name) {
    var sql = new SQLException("failed", "23000", code);
    return new DataIntegrityViolationException(
        "failed", new ConstraintViolationException("failed", sql, name));
  }
}
