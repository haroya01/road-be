package com.haroya.road.flag;

import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class Notebooks {
  static final String VISIBLE =
      """
    f.moderationHidden=false and f.author not in :blocked
    and not exists (select 1 from FlagReceipt r where r.flag=f.id and r.viewer=:viewer and r.hidden=true)
    and not exists (select 1 from FlagHide h where h.flag=f.id and h.viewer=:viewer)
    """;
  private static final String STATION =
      " from PeopleFlag f where f.station=:station and " + VISIBLE;
  private final EntityManager em;
  private final BlockList blocks;
  private final DeviceDirectory devices;

  Notebooks(EntityManager em, BlockList blocks, DeviceDirectory devices) {
    this.em = em;
    this.blocks = blocks;
    this.devices = devices;
  }

  record Page(List<PeopleFlag.Card> cards, long total) {}

  record Pile(String station, long count, long newest) {}

  private record Summary(String station, long count, LocalDateTime latest) {
    Pile pile() {
      return new Pile(station, count, FlagHandout.dayOf(latest.toInstant(ZoneOffset.UTC)));
    }
  }

  List<Pile> piles(Viewer viewer) {
    return em
        .createQuery(
            "select f.station,count(*),max(f.createdAt) from PeopleFlag f where "
                + VISIBLE
                + " group by f.station order by f.station",
            Summary.class)
        .setParameter("viewer", viewer.id())
        .setParameter("blocked", blocks.hiddenEitherWay(viewer))
        .getResultList()
        .stream()
        .map(Summary::pile)
        .toList();
  }

  Page page(Viewer viewer, String station, Long before, int limit) {
    var blocked = blocks.hiddenEitherWay(viewer);
    var total =
        at("select count(*)" + STATION, Long.class, station, viewer.id(), blocked)
            .getSingleResult();
    var flags =
        at(
                "select f" + STATION + " and (:before is null or f.id<:before) order by f.id desc",
                PeopleFlag.class,
                station,
                viewer.id(),
                blocked)
            .setParameter("before", before)
            .setMaxResults(limit)
            .getResultList();
    var authors = flags.stream().map(PeopleFlag::author).collect(Collectors.toSet());
    var names =
        devices.findAll(authors).stream()
            .collect(
                Collectors.toMap(DeviceDirectory.Author::id, DeviceDirectory.Author::nickname));
    return new Page(
        flags.stream().map(f -> f.card(viewer.id(), names.get(f.author()))).toList(), total);
  }

  private <T> TypedQuery<T> at(
      String query, Class<T> type, String station, UUID viewer, Set<UUID> blocked) {
    return em.createQuery(query, type)
        .setParameter("station", station)
        .setParameter("viewer", viewer)
        .setParameter("blocked", blocked);
  }
}
