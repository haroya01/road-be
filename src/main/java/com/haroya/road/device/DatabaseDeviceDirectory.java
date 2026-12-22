package com.haroya.road.device;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.DeviceRepository.Entry;
import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.Viewer;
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
    return exact(mark).map(Entry::publicAuthor);
  }

  @Override
  public Optional<Author> named(String nickname) {
    try {
      return repository.findByNicknameKey(new Nickname(nickname).key()).map(Entry::publicAuthor);
    } catch (ApiException invalid) {
      return Optional.empty();
    }
  }

  @Override
  public Optional<Author> visibleProfile(String mark, Viewer viewer) {
    return exact(mark)
        .filter(entry -> visible(entry, viewer.id()))
        .map(entry -> new Author(entry.id(), entry.nickname(), entry.mark()));
  }

  private static boolean visible(Entry entry, UUID viewer) {
    return !entry.moderationHidden() || entry.id().equals(viewer);
  }

  private Optional<Entry> exact(String mark) {
    return repository.findByMark(mark).filter(entry -> entry.mark().equals(mark));
  }

  @Override
  public List<Author> findAll(Collection<UUID> ids) {
    if (ids.isEmpty()) {
      return List.of();
    }
    var requested = new LinkedHashSet<>(ids);
    var authors = new HashMap<UUID, Author>();
    for (var entry : repository.findByIdIn(requested)) {
      authors.put(entry.id(), entry.publicAuthor());
    }
    return requested.stream().map(authors::get).filter(Objects::nonNull).toList();
  }
}
