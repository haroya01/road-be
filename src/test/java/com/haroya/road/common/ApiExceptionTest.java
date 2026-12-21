package com.haroya.road.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ApiExceptionTest {
  @Test
  void rejectsReservedKey() {
    var error = ApiException.badRequest("invalid");
    assertThatThrownBy(() -> error.with("error", "replacement"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(error.details()).isEmpty();
  }

  @Test
  void detailsCannotBeChangedThroughAccessor() {
    var error = ApiException.badRequest("invalid").with("field", "name");
    assertThatThrownBy(() -> error.details().put("error", "replacement"))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThat(error.details()).containsOnlyKeys("field");
  }
}
