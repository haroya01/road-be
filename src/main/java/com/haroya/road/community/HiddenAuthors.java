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

  boolean hides(UUID viewer, UUID author) {
    return !author.equals(viewer) && suspensions.contains(author);
  }

  Set<UUID> from(Viewer viewer) {
    var suspended = suspensions.all();
    if (viewer.isAnonymous() || !suspended.contains(viewer.id())) return suspended;
    var hidden = new HashSet<>(suspended);
    hidden.remove(viewer.id());
    return hidden;
  }
}
