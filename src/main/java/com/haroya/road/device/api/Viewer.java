package com.haroya.road.device.api;

import java.util.UUID;

public record Viewer(UUID id, String mark) {
  public Viewer {
    if ((id == null) != (mark == null)) {
      throw new IllegalArgumentException("id and mark must both be present or absent");
    }
  }

  public static Viewer anonymous() {
    return new Viewer(null, null);
  }

  public boolean isAnonymous() {
    return id == null;
  }
}
