package com.haroya.road.legacy;

import static java.util.stream.Collectors.toMap;

import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.moderation.api.ReportQuery;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
class NoteQuery {
  private final EntityManager em;
  private final BlockList blocks;
  private final ReportQuery reports;

  NoteQuery(EntityManager em, BlockList blocks, ReportQuery reports) {
    this.em = em;
    this.blocks = blocks;
    this.reports = reports;
  }

  record Hidden(Set<UUID> authors, List<Long> notes) {
    void requireVisible(Note note) {
      note.requirePublic();
      if (authors.contains(note.deviceId()) || notes.contains(note.id())) {
        throw NoteError.NOT_FOUND.exception();
      }
    }
  }

  Hidden hidden(Viewer viewer) {
    return new Hidden(
        blocks.hiddenBy(viewer),
        reports.reportedBy(viewer, Kind.NOTE).stream().map(Long::valueOf).toList());
  }

  private static Optional<Note> lock(TypedQuery<Note> query) {
    return Optional.ofNullable(
        query.setLockMode(LockModeType.PESSIMISTIC_WRITE).getSingleResultOrNull());
  }

  Optional<Note> lockRoot(long id) {
    return lock(
        em.createQuery(
                """
                select r from Note r where r.parentId is null and r.id =
                  (select coalesce(n.parentId, n.id) from Note n where n.id = :id)
                """,
                Note.class)
            .setParameter("id", id));
  }

  Optional<Note> lockTarget(Note root, long id) {
    if (id == root.id()) return Optional.of(root);
    return lock(
        em.createQuery("select n from Note n where n.id = :id and n.parentId = :root", Note.class)
            .setParameter("id", id)
            .setParameter("root", root.id()));
  }

  Note lockVisible(Viewer viewer, long id, boolean reporting) {
    var root = lockRoot(id).orElseThrow(NoteError.NOT_FOUND::exception);
    var target = lockTarget(root, id).orElseThrow(NoteError.NOT_FOUND::exception);
    var hidden = reporting ? new Hidden(blocks.hiddenBy(viewer), List.of()) : hidden(viewer);
    hidden.requireVisible(root);
    if (id != root.id()) hidden.requireVisible(target);
    return target;
  }

  private <T> TypedQuery<T> visible(
      Hidden hidden, String select, String conditions, Class<T> type) {
    return em.createQuery(
            select
                + " from Note n where n.moderationHidden = false and n.deviceId not in :blocked and n.id not in :reported and "
                + conditions,
            type)
        .setParameter("blocked", hidden.authors())
        .setParameter("reported", hidden.notes());
  }

  record Filter(Long before, List<String> stations, String category, Instant since) {}

  List<Note> timeline(Hidden hidden, Filter filter, int limit) {
    String where =
        "n.parentId is null"
            + (filter.before() == null ? "" : " and n.id < :before")
            + (filter.stations().isEmpty() ? "" : " and n.stationId in :stations")
            + (filter.category() == null ? "" : " and n.category = :category")
            + (filter.since() == null ? "" : " and n.createdAt >= :since");
    var query = visible(hidden, "select n", where + " order by n.id desc", Note.class);
    if (filter.before() != null) query.setParameter("before", filter.before());
    if (!filter.stations().isEmpty()) query.setParameter("stations", filter.stations());
    if (filter.category() != null) query.setParameter("category", filter.category());
    if (filter.since() != null) query.setParameter("since", filter.since());
    return query.setMaxResults(limit).getResultList();
  }

  boolean hasRoot(Hidden hidden, long id) {
    return !visible(hidden, "select n.id", "n.id = :id and n.parentId is null", Long.class)
        .setParameter("id", id)
        .getResultList()
        .isEmpty();
  }

  List<Note> replies(Hidden hidden, long root, long after, int limit) {
    return visible(
            hidden,
            "select n",
            "n.parentId = :root and n.id > :after order by n.id asc",
            Note.class)
        .setParameter("root", root)
        .setParameter("after", after)
        .setMaxResults(limit)
        .getResultList();
  }

  private record Count(long parent, long total) {}

  Map<Long, Long> replyCounts(Hidden hidden, List<Long> ids) {
    return visible(
            hidden,
            "select n.parentId, count(n)",
            "n.parentId in :ids group by n.parentId",
            Count.class)
        .setParameter("ids", ids)
        .getResultList()
        .stream()
        .collect(toMap(Count::parent, Count::total));
  }

  record Likes(long id, long total, long mine) {}

  Map<Long, Likes> likes(UUID viewer, List<Long> ids) {
    if (ids.isEmpty()) return Map.of();
    return em
        .createQuery(
            """
        select l.noteId, count(l), sum(case when l.deviceId = :viewer then 1 else 0 end)
        from NoteLike l where l.noteId in :ids group by l.noteId
        """,
            Likes.class)
        .setParameter("viewer", viewer)
        .setParameter("ids", ids)
        .getResultList()
        .stream()
        .collect(toMap(Likes::id, like -> like));
  }
}
