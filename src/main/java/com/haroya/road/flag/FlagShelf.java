package com.haroya.road.flag;

import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.flag.PeopleFlag.Content;
import com.haroya.road.flag.PeopleFlag.Planted;
import com.haroya.road.moderation.api.BlockList;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class FlagShelf {
  private final EntityManager em;
  private final BlockList blocks;
  private final DeviceDirectory devices;

  FlagShelf(EntityManager em, BlockList blocks, DeviceDirectory devices) {
    this.em = em;
    this.blocks = blocks;
    this.devices = devices;
  }

  record Result(List<Planted> planted, List<Received> received) {}

  sealed interface Received permits Locked, Opened {}

  private record Locked(long id, String station, String title, long expires) implements Received {}

  private record Opened(long id, String station, String title, Content content)
      implements Received {}

  private record Receipt(
      long id,
      String station,
      String title,
      long expires,
      UUID author,
      String body,
      boolean hasPhoto) {
    Received item(Map<UUID, String> names) {
      if (body == null) return new Locked(id, station, title, expires);
      return new Opened(id, station, title, new Content(body, names.get(author), hasPhoto));
    }
  }

  @Transactional(readOnly = true)
  Result read(Viewer viewer, long day) {
    var receipts = received(viewer.id(), day, blocks.hiddenBy(viewer));
    var authors = new HashSet<UUID>();
    authors.add(viewer.id());
    for (var receipt : receipts) if (receipt.body != null) authors.add(receipt.author);
    var names = new HashMap<UUID, String>();
    for (var author : devices.findAll(authors)) names.put(author.id(), author.nickname());
    var planted =
        em.createQuery(
                """
        select f from PeopleFlag f where f.author=:viewer and f.moderationHidden=false
        order by f.id desc
        """,
                PeopleFlag.class)
            .setParameter("viewer", viewer.id())
            .getResultList();
    var dates = openings(viewer.id());
    return new Result(
        planted.stream()
            .map(f -> f.planted(names.get(viewer.id()), dates.getOrDefault(f.id(), List.of())))
            .toList(),
        receipts.stream().map(r -> r.item(names)).toList());
  }

  private List<Receipt> received(UUID viewer, long day, Set<UUID> blocked) {
    return em.createQuery(
            """
        select f.id,f.station,f.title,r.expiresDay,f.author,
               case when r.openedDay is not null then f.body end, f.photoHash is not null
        from FlagReceipt r join PeopleFlag f on f.id=r.flag
        where r.viewer=:viewer and r.hidden=false and (r.openedDay is not null or r.expiresDay>:day)
          and f.moderationHidden=false and f.author not in :blocked
        order by r.day desc,r.flag desc
        """,
            Receipt.class)
        .setParameter("viewer", viewer)
        .setParameter("day", day)
        .setParameter("blocked", blocked)
        .getResultList();
  }

  private record Count(long flag, long day, long total) {}

  private Map<Long, List<Integer>> openings(UUID viewer) {
    var counts =
        em.createQuery(
                """
        select r.flag,r.openedDay,count(*) from PeopleFlag f join FlagReceipt r on r.flag=f.id
        where f.author=:viewer and f.moderationHidden=false and r.openedDay is not null
        group by r.flag,r.openedDay order by r.openedDay desc
        """,
                Count.class)
            .setParameter("viewer", viewer)
            .getResultList();
    var dates = new HashMap<Long, List<Integer>>();
    for (var row : counts) {
      dates
          .computeIfAbsent(row.flag, id -> new ArrayList<>())
          .addAll(Collections.nCopies(Math.toIntExact(row.total), Math.toIntExact(row.day)));
    }
    return dates;
  }
}
