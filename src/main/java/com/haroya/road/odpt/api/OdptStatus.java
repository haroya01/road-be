package com.haroya.road.odpt.api;

public interface OdptStatus {
  enum State {
    MISSING,
    PRESENT,
    REJECTED
  }

  State standard();

  State challenge();
}
