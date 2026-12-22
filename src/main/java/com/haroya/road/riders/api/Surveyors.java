package com.haroya.road.riders.api;

import java.util.UUID;

public interface Surveyors {
  boolean contains(UUID device);

  boolean appoint(UUID device);

  boolean dismiss(UUID device);
}
