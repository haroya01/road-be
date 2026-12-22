package com.haroya.road.device.api;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DeviceDirectory {
  record Author(UUID id, String nickname, String mark) {}

  Optional<Author> byMark(String mark);

  Optional<Author> named(String nickname);

  Optional<Author> visibleProfile(String mark, Viewer viewer);

  List<Author> findAll(Collection<UUID> ids);
}
