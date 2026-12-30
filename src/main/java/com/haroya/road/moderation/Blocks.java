package com.haroya.road.moderation;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.device.api.Suspensions;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Blocks implements BlockList {
  static final int PAGE_SIZE = 50;
  private final BlockRepository blocks;
  private final DeviceDirectory devices;
  private final Clock clock;
  private final DeviceLifecycle lifecycle;
  private final Suspensions suspensions;

  Blocks(
      DeviceLifecycle lifecycle,
      BlockRepository blocks,
      DeviceDirectory devices,
      Clock clock,
      Suspensions suspensions) {
    this.suspensions = suspensions;
    this.lifecycle = lifecycle;
    this.blocks = blocks;
    this.devices = devices;
    this.clock = clock;
  }

  @Transactional
  void block(CurrentDevice device, String mark) {
    UUID blocked = target(device, mark);
    if (blocks.exists(device.id(), blocked)) return;
    blocks.insert(
        new Block(device.id(), blocked, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
  }

  @Transactional
  void unblock(CurrentDevice device, String mark) {
    blocks.unblock(device.id(), target(device, mark));
  }

  private UUID target(CurrentDevice device, String mark) {
    return lifecycle.lockTarget(device, mark).orElseThrow(ModerationError.BLOCK_TARGET::badRequest);
  }

  @Override
  @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
  public Set<UUID> hiddenBy(Viewer viewer) {
    return viewer.isAnonymous()
        ? suspensions.all()
        : withSuspensions(viewer, blocks.hiddenBy(viewer.id()));
  }

  @Override
  @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
  public Set<UUID> hiddenEitherWay(Viewer viewer) {
    return viewer.isAnonymous()
        ? suspensions.all()
        : withSuspensions(viewer, blocks.eitherWay(viewer.id()));
  }

  private Set<UUID> withSuspensions(Viewer viewer, Set<UUID> blocked) {
    var suspended = suspensions.all();
    if (suspended.isEmpty()) return blocked;
    var hidden = new HashSet<>(blocked);
    hidden.addAll(suspended);
    hidden.remove(viewer.id());
    return hidden;
  }

  @Override
  @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
  public boolean hides(Viewer viewer, UUID author) {
    if (author.equals(viewer.id())) return false;
    return suspensions.contains(author)
        || (!viewer.isAnonymous() && blocks.exists(viewer.id(), author));
  }

  @Override
  @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
  public boolean blockedBetween(UUID first, UUID second) {
    return blocks.existsEitherWay(first, second);
  }

  record Person(String mark, String nickname) {}

  record Page(List<String> marks, List<Person> people, String nextCursor) {}

  @Transactional(readOnly = true)
  Page page(CurrentDevice device, String cursor, int limit) {
    if (limit < 1 || limit > PAGE_SIZE) throw ModerationError.BLOCK_PAGE.badRequest();
    var after = cursor == null ? null : BlockCursor.decode(cursor);
    var rows = blocks.page(device.id(), after, limit + 1);
    var page = rows.subList(0, Math.min(rows.size(), limit));
    var ids = page.stream().map(BlockCursor::blocked).toList();
    var people =
        devices.findAll(ids).stream().map(a -> new Person(a.mark(), a.nickname())).toList();
    return new Page(
        people.stream().map(Person::mark).toList(),
        people,
        rows.size() > limit ? page.getLast().encode() : null);
  }
}
