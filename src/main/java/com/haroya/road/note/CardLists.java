package com.haroya.road.note;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toMap;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.DeviceDirectory.Author;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.moderation.api.ReportQuery;
import com.haroya.road.note.CardImageStore.Photo;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class CardLists {
  private static final int SIZE = 12;
  private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
  private static final String FIELDS =
      "c.id,c.author,c.kind,c.setLabel,c.message,c.showPhotos,c.backPhotoCount,c.publishAt";
  private static final String VISIBLE =
      """
       where c.publishAt<=:now and c.moderationHidden=false
       and c.author not in :blocked and c.id not in :reported and
      """;
  private static final String STATION = "c.kind='station' and c.stationId=:station";
  private static final String TODAY = "c.publishAt>=:start";
  private final EntityManager em;
  private final DeviceDirectory devices;
  private final BlockList blocks;
  private final ReportQuery reports;
  private final Clock clock;
  private final CardImageStore images;

  CardLists(
      EntityManager em,
      DeviceDirectory devices,
      BlockList blocks,
      ReportQuery reports,
      Clock clock,
      CardImageStore images) {
    this.images = images;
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

  private record Ranked(Row card, long count, boolean liked) {
    Item item(Author writer) {
      return card.item(writer, count, liked);
    }
  }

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
      return item(writer, likes == null ? 0 : likes.count(), likes != null && likes.mine() > 0);
    }

    Item item(Author writer, long count, boolean liked) {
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
          count,
          liked);
    }

    CardCursor cursor() {
      return new CardCursor(publishAt, id);
    }
  }

  enum Sort {
    NEW,
    POPULAR
  }

  private record Filter(Instant now, Set<UUID> excludedAuthors, List<Long> reported) {
    Filter excluding(UUID author) {
      var excluded = new HashSet<>(excludedAuthors);
      excluded.add(author);
      return new Filter(now, excluded, reported);
    }

    LocalDateTime tokyoMidnight() {
      var start = now.atZone(TOKYO).toLocalDate().atStartOfDay(TOKYO);
      return LocalDateTime.ofInstant(start.toInstant(), ZoneOffset.UTC);
    }
  }

  Page station(Viewer viewer, String station, CardCursor cursor) {
    var filter = filter(viewer);
    var rows = newest(filter, STATION, cursor).setParameter("station", station).getResultList();
    long total =
        cursor == null && rows.size() <= SIZE
            ? rows.size()
            : visible(filter, "select count(c.id) from Card c" + VISIBLE + STATION, Long.class)
                .setParameter("station", station)
                .getSingleResult();
    return newestPage(viewer, rows, null, total);
  }

  Page person(Viewer viewer, String mark, CardCursor cursor) {
    var author = devices.visibleProfile(mark, viewer).orElseThrow(CardError.NOT_FOUND::exception);
    var query =
        newest(filter(viewer), "c.author=:author", cursor).setParameter("author", author.id());
    return newestPage(viewer, query.getResultList(), author, null);
  }

  record Shared(
      long id,
      String status,
      Instant publishAt,
      boolean hidden,
      String kind,
      String setLabel,
      List<String> stationIds,
      String message,
      URI thumbUrl,
      URI imageUrl,
      List<URI> backPhotoUrls,
      long likeCount) {}

  record SharedPage(List<Shared> items, String nextCursor) {}

  private record Owned(
      long id,
      String kind,
      String setLabel,
      String stationId,
      String secondStationId,
      String message,
      LocalDateTime publishAt,
      boolean hidden) {}

  SharedPage shared(UUID author, CardCursor cursor) {
    String seek =
        cursor == null ? "" : " and (c.publishAt<:time or (c.publishAt=:time and c.id<:id))";
    var query =
        em.createQuery(
                """
                select c.id,c.kind,c.setLabel,c.stationId,c.secondStationId,c.message,c.publishAt,c.moderationHidden
                from Card c where c.author=:author"""
                    + seek
                    + " order by c.publishAt desc,c.id desc",
                Owned.class)
            .setParameter("author", author)
            .setMaxResults(SIZE + 1);
    if (cursor != null)
      query.setParameter("time", cursor.publishAt()).setParameter("id", cursor.id());
    var rows = query.getResultList();
    if (rows.isEmpty()) return new SharedPage(List.of(), null);
    var page = rows.subList(0, Math.min(SIZE, rows.size()));
    var ids = page.stream().map(Owned::id).toList();
    var photos = images.ownedBy(author, ids).stream().collect(groupingBy(Photo::card));
    var likes = likes(author, ids);
    var now = clock.instant();
    var items =
        page.stream()
            .map(row -> shared(row, photos.getOrDefault(row.id(), List.of()), likes, now))
            .toList();
    var last = page.getLast();
    return new SharedPage(
        items, rows.size() > SIZE ? new CardCursor(last.publishAt(), last.id()).encode() : null);
  }

  private static Shared shared(Owned row, List<Photo> photos, Map<Long, Likes> likes, Instant now) {
    var receipt = new Card.Publication(row.id(), row.publishAt(), row.hidden()).receipt(now);
    var liked = likes.get(row.id());
    return new Shared(
        row.id(),
        receipt.status(),
        receipt.publishAt(),
        row.hidden(),
        row.kind(),
        row.setLabel(),
        Stream.of(row.stationId(), row.secondStationId()).filter(Objects::nonNull).toList(),
        row.message(),
        photo(photos, "thumb"),
        photo(photos, "front"),
        photos.stream().filter(p -> p.role().equals("back")).map(Photo::url).toList(),
        liked == null ? 0 : liked.count());
  }

  private static URI photo(List<Photo> photos, String role) {
    return photos.stream()
        .filter(p -> p.role().equals(role))
        .map(Photo::url)
        .findFirst()
        .orElse(null);
  }

  Page stories(Viewer viewer, Sort sort, String cursor) {
    var popular = sort == Sort.POPULAR ? PopularCursor.decode(cursor) : null;
    var newest = sort == Sort.NEW ? CardCursor.decode(cursor) : null;
    var filter = filter(viewer);
    if (!viewer.isAnonymous()) filter = filter.excluding(viewer.id());
    var start = filter.tokyoMidnight();
    var boundary = popular == null ? newest : popular.card();
    if (boundary != null && boundary.publishAt().isBefore(start))
      return new Page(List.of(), null, null);
    if (sort == Sort.POPULAR) return popular(viewer, filter, start, popular);
    var rows = newest(filter, TODAY, newest).setParameter("start", start).getResultList();
    return newestPage(viewer, rows, null, null);
  }

  private Filter filter(Viewer viewer) {
    return new Filter(
        clock.instant(),
        blocks.hiddenBy(viewer),
        reports.reportedBy(viewer, Kind.CARD).stream().map(Long::valueOf).toList());
  }

  private <T> TypedQuery<T> visible(Filter filter, String hql, Class<T> type) {
    return em.createQuery(hql, type)
        .setParameter("now", LocalDateTime.ofInstant(filter.now(), ZoneOffset.UTC))
        .setParameter("blocked", filter.excludedAuthors())
        .setParameter("reported", filter.reported());
  }

  private TypedQuery<Row> newest(Filter filter, String scope, CardCursor cursor) {
    String seek =
        cursor == null ? "" : " and (c.publishAt<:time or (c.publishAt=:time and c.id<:id))";
    var query =
        visible(
                filter,
                "select "
                    + FIELDS
                    + " from Card c"
                    + VISIBLE
                    + scope
                    + seek
                    + " order by c.publishAt desc,c.id desc",
                Row.class)
            .setMaxResults(SIZE + 1);
    if (cursor != null)
      query.setParameter("time", cursor.publishAt()).setParameter("id", cursor.id());
    return query;
  }

  private Page popular(Viewer viewer, Filter filter, LocalDateTime start, PopularCursor cursor) {
    String seek =
        cursor == null
            ? " group by c.id"
            : """
         and c.id<>:id group by c.id
         having count(l.cardId)<:likes or (count(l.cardId)=:likes and c.id<:id)
        """;
    String hql =
        """
        select new com.haroya.road.note.CardLists$Row(%s), p.likes, mine.cardId is not null
        from (
          select c.id as id, count(l.cardId) as likes
          from Card c left join CardLike l on l.cardId=c.id
          %s
          order by count(l.cardId) desc, c.id desc limit :size
        ) p
        join Card c on c.id=p.id
        left join CardLike mine on mine.cardId=p.id and mine.deviceId=:viewer
        order by p.likes desc, p.id desc
        """
            .formatted(FIELDS, VISIBLE + TODAY + seek);
    var query =
        visible(filter, hql, Ranked.class)
            .setParameter("viewer", viewer.id())
            .setParameter("start", start)
            .setParameter("size", SIZE + 1);
    if (cursor != null)
      query.setParameter("id", cursor.card().id()).setParameter("likes", cursor.likes());
    var rows = query.getResultList();
    if (rows.isEmpty()) return new Page(List.of(), null, null);
    var page = rows.subList(0, Math.min(SIZE, rows.size()));
    var authors = authors(page.stream().map(r -> r.card().author()).toList());
    var items = page.stream().map(r -> r.item(authors.get(r.card().author()))).toList();
    var last = page.getLast();
    String next =
        rows.size() > SIZE ? new PopularCursor(last.count(), last.card().cursor()).encode() : null;
    return new Page(items, next, null);
  }

  private Map<UUID, Author> authors(List<UUID> ids) {
    return devices.findAll(ids).stream().collect(toMap(Author::id, a -> a));
  }

  private Page newestPage(Viewer viewer, List<Row> rows, Author person, Long total) {
    if (rows.isEmpty()) return new Page(List.of(), null, total);
    var page = rows.subList(0, Math.min(SIZE, rows.size()));
    var authors =
        person == null
            ? authors(page.stream().map(Row::author).toList())
            : Map.of(person.id(), person);
    var likes = likes(viewer.id(), page.stream().map(Row::id).toList());
    var items =
        page.stream().map(row -> row.item(authors.get(row.author()), likes.get(row.id()))).toList();
    String next = rows.size() > SIZE ? page.getLast().cursor().encode() : null;
    return new Page(items, next, total);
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
