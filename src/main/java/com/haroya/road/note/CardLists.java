package com.haroya.road.note;

import static java.util.stream.Collectors.toMap;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.DeviceDirectory.Author;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.moderation.api.ReportQuery;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class CardLists {
  private static final int SIZE = 12;
  private final EntityManager em;
  private final DeviceDirectory devices;
  private final BlockList blocks;
  private final ReportQuery reports;
  private final Clock clock;

  CardLists(
      EntityManager em,
      DeviceDirectory devices,
      BlockList blocks,
      ReportQuery reports,
      Clock clock) {
    this.em = em;
    this.devices = devices;
    this.blocks = blocks;
    this.reports = reports;
    this.clock = clock;
  }

  record Page(
      List<Item> items, String nextCursor, @JsonInclude(JsonInclude.Include.NON_NULL) Long total) {}

  record Byline(String mark, String name) {}

  record Item(
      long id,
      String kind,
      String setLabel,
      String message,
      Byline author,
      String thumbUrl,
      String imageUrl,
      List<String> backPhotoUrls,
      long likeCount,
      boolean likedByMe) {}

  private record Likes(long id, long count, long mine) {}

  private record Row(
      long id,
      UUID author,
      String kind,
      String setLabel,
      String message,
      boolean showPhotos,
      int backPhotoCount,
      LocalDateTime publishAt) {
    Item item(Author writer, Likes likes) {
      String path = "/api/cards/" + id;
      return new Item(
          id,
          kind,
          setLabel,
          message,
          new Byline(writer.mark(), writer.nickname()),
          path + "/thumb",
          path + "/image",
          IntStream.range(0, showPhotos ? backPhotoCount : 0)
              .mapToObj(i -> path + "/back/" + i)
              .toList(),
          likes == null ? 0 : likes.count(),
          likes != null && likes.mine() > 0);
    }

    String cursor() {
      return new CardCursor(publishAt, id).encode();
    }
  }

  private record Filter(
      LocalDateTime now, Set<UUID> blocked, List<Long> reported, String station, Author person) {}

  Page station(Viewer viewer, String station, CardCursor cursor) {
    var filter = filter(viewer, station, null);
    long total = visible(filter, "select count(c.id)", "", Long.class).getSingleResult();
    return page(viewer, filter, cursor, total);
  }

  Page person(Viewer viewer, String mark, CardCursor cursor) {
    var author = devices.visibleProfile(mark, viewer).orElseThrow(CardError.NOT_FOUND::exception);
    return page(viewer, filter(viewer, null, author), cursor, null);
  }

  private Filter filter(Viewer viewer, String station, Author person) {
    return new Filter(
        LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC),
        blocks.hiddenBy(viewer),
        reports.reportedBy(viewer, Kind.CARD).stream().map(Long::valueOf).toList(),
        station,
        person);
  }

  private <T> TypedQuery<T> visible(Filter filter, String select, String suffix, Class<T> type) {
    String scope =
        filter.person() == null ? "c.kind='station' and c.stationId=:target" : "c.author=:target";
    return em.createQuery(
            select
                + """
         from Card c where c.publishAt<=:now and c.moderationHidden=false
         and c.author not in :blocked and c.id not in :reported and
        """
                + scope
                + suffix,
            type)
        .setParameter("now", filter.now())
        .setParameter("blocked", filter.blocked())
        .setParameter("reported", filter.reported())
        .setParameter("target", filter.person() == null ? filter.station() : filter.person().id());
  }

  private Page page(Viewer viewer, Filter filter, CardCursor cursor, Long total) {
    String seek =
        cursor == null ? "" : " and (c.publishAt<:time or (c.publishAt=:time and c.id<:id))";
    var query =
        visible(
            filter,
            "select c.id,c.author,c.kind,c.setLabel,c.message,c.showPhotos,c.backPhotoCount,c.publishAt",
            seek + " order by c.publishAt desc,c.id desc",
            Row.class);
    if (cursor != null)
      query.setParameter("time", cursor.publishAt()).setParameter("id", cursor.id());
    var rows = query.setMaxResults(SIZE + 1).getResultList();
    if (rows.isEmpty()) return new Page(List.of(), null, total);
    var page = rows.subList(0, Math.min(SIZE, rows.size()));
    var authors =
        filter.person() == null
            ? devices.findAll(page.stream().map(Row::author).toList()).stream()
                .collect(toMap(Author::id, a -> a))
            : Map.of(filter.person().id(), filter.person());
    var likes = likes(viewer.id(), page.stream().map(Row::id).toList());
    var items =
        page.stream().map(row -> row.item(authors.get(row.author()), likes.get(row.id()))).toList();
    return new Page(items, rows.size() > SIZE ? page.getLast().cursor() : null, total);
  }

  private Map<Long, Likes> likes(UUID viewer, List<Long> ids) {
    return em
        .createQuery(
            """
        select l.cardId, count(l), sum(case when l.deviceId=:viewer then 1 else 0 end)
        from CardLike l where l.cardId in :ids group by l.cardId
        """,
            Likes.class)
        .setParameter("viewer", viewer)
        .setParameter("ids", ids)
        .getResultList()
        .stream()
        .collect(toMap(Likes::id, like -> like));
  }
}
