package com.haroya.road.moderation.api;

import com.haroya.road.common.DuplicateKey;
import org.springframework.dao.DataIntegrityViolationException;

public final class BlockWrite {
  private BlockWrite() {}

  public static void put(String pairConstraint, Runnable write) {
    try {
      write.run();
    } catch (DataIntegrityViolationException e) {
      DuplicateKey.requireMatch(e, pairConstraint);
    }
  }
}
