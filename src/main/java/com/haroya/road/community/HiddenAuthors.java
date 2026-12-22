package com.haroya.road.community;

import com.haroya.road.device.api.Suspensions;
import com.haroya.road.device.api.Viewer;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class HiddenAuthors {
  private final Suspensions suspensions;

  HiddenAuthors(Suspensions suspensions) {
    this.suspensions = suspensions;
  }

  Set<UUID> from(Viewer viewer) {
    var hidden = new HashSet<>(suspensions.all());
    if (!viewer.isAnonymous()) hidden.remove(viewer.id());
    return hidden;
  }
}
