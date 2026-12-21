package com.haroya.road.device;

import com.haroya.road.device.api.DeviceDirectory;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class DatabaseDeviceDirectory implements DeviceDirectory {
  private final DeviceRepository repository;

  DatabaseDeviceDirectory(DeviceRepository repository) {
    this.repository = repository;
  }

  @Override
  public Optional<Author> byMark(String mark) {
    return repository.findByMark(mark);
  }

  @Override
  public List<Author> findAll(Collection<UUID> ids) {
    if (ids.isEmpty()) {
      return List.of();
    }
    var requested = new LinkedHashSet<>(ids);
    var authors = new HashMap<UUID, Author>();
    for (var author : repository.findByIdIn(requested)) {
      authors.put(author.id(), author);
    }
    return requested.stream().map(authors::get).filter(Objects::nonNull).toList();
  }
}
