package com.haroya.road.device.api;

public interface AppleStatus {
  enum State {
    MISSING,
    PRESENT,
    REJECTED
  }

  State key();

  long pending();
}
