package com.haroya.road.moderation;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.haroya.road.device.api.CurrentDevice;
import java.sql.SQLException;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;

class BlockConflictTest {
  private final CurrentDevice device = new CurrentDevice(UUID.randomUUID(), "viewer", "self");
  private final Blocks blocks = mock(Blocks.class);
  private final BlockController controller = new BlockController(blocks);

  @Test
  void recognizesOnlyPairDuplicates() {
    put(failure("blocks.PRIMARY", 1062));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {"PRIMARY", "other.PRIMARY", "blocks_blocker_fk", "blocks.blocks_blocked_fk"})
  void doesNotHideOtherConstraints(String constraint) {
    assertPropagated(failure(constraint, 1062));
  }

  @Test
  void doesNotHideOtherIntegrityFailures() {
    assertPropagated(failure("blocks.PRIMARY", 1452));
    assertPropagated(new DataIntegrityViolationException("blocks.PRIMARY"));
  }

  private void assertPropagated(DataIntegrityViolationException failure) {
    assertThatThrownBy(() -> put(failure)).isSameAs(failure);
  }

  private void put(DataIntegrityViolationException failure) {
    doThrow(failure).when(blocks).block(device, "target");
    controller.block(device, "target");
  }

  private static DataIntegrityViolationException failure(String constraint, int code) {
    var cause = new SQLException("failed", "23000", code);
    return new DataIntegrityViolationException(
        "failed", new ConstraintViolationException("failed", cause, constraint));
  }
}
