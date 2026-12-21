package com.haroya.road.community;

import static java.util.stream.Collectors.toMap;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
class CommunityQuery {
  private final EntityManager em;

  CommunityQuery(EntityManager em) {
    this.em = em;
  }

  record Visibility(Instant now, UUID viewer, Set<UUID> blocked, List<Long> reported) {}

  record Filter(List<String> lines, String kind, Long before) {}

  private <T> TypedQuery<T> visible(Visibility v, String select, String where, Class<T> type) {
    return em.createQuery(
            select
                + """
         from CommunityPost p
         where p.createdAt <= :now and p.expiresAt > :now and not p.moderationHidden
           and p.deviceId not in :blocked and p.id not in :reported
           and not exists (select 1 from CommunityBlock b
                           where b.blocker = :viewer and b.blocked = p.deviceId)
           and
        """
                + where,
            type)
        .setParameter("now", v.now())
        .setParameter("blocked", v.blocked())
        .setParameter("reported", v.reported())
        .setParameter("viewer", v.viewer());
  }

  UUID originalPoster(Visibility v, long id) {
    return visible(
            v,
            "select p.deviceId",
            "p.id = :id and p.parentId is null and p.kind = 'murmur'",
            UUID.class)
        .setParameter("id", id)
        .getResultList()
        .stream()
        .findFirst()
        .orElseThrow(CommunityError.NOT_FOUND::exception);
  }

  List<CommunityPost> posts(Visibility v, Long parent, Filter filter, int limit) {
    String where =
        (parent == null ? "p.parentId is null" : "p.parentId = :parent")
            + (filter.before() == null ? "" : " and p.id < :before")
            + (filter.kind() == null ? "" : " and p.kind = :kind")
            + (filter.lines().isEmpty() ? "" : " and p.lineId in :lines")
            + " order by p.id desc";
    var query = visible(v, "select p", where, CommunityPost.class);
    if (parent != null) query.setParameter("parent", parent);
    if (filter.before() != null) query.setParameter("before", filter.before());
    if (filter.kind() != null) query.setParameter("kind", filter.kind());
    if (!filter.lines().isEmpty()) query.setParameter("lines", filter.lines());
    return query.setMaxResults(limit).getResultList();
  }

  private record Replies(long parent, long total) {}

  Map<Long, Long> replyCounts(Visibility v, List<Long> ids) {
    return visible(
            v,
            "select p.parentId, count(p)",
            "p.parentId in :ids group by p.parentId",
            Replies.class)
        .setParameter("ids", ids)
        .getResultList()
        .stream()
        .collect(toMap(Replies::parent, Replies::total));
  }

  record Agreements(long post, long agreements, boolean agreed) {}

  Map<Long, Agreements> agreements(UUID viewer, List<Long> ids) {
    return em
        .createQuery(
            """
        select postId, count(*), count(case when deviceId = :viewer then 1 end) > 0
        from PostAgreement where postId in :ids group by postId
        """,
            Agreements.class)
        .setParameter("viewer", viewer)
        .setParameter("ids", ids)
        .getResultList()
        .stream()
        .collect(toMap(Agreements::post, a -> a));
  }

  record Official(String line, Instant issuedAt, long agreements, boolean agreed) {}

  List<Official> official(UUID viewer, List<String> lines, Instant now) {
    var query =
        em.createQuery(
                """
        select lineId, issuedAt, count(*), count(case when deviceId = :viewer then 1 end) > 0
        from OfficialAgreement where issuedAt > :since and issuedAt <= :now
        """
                    + (lines.isEmpty() ? "" : " and lineId in :lines")
                    + " group by lineId, issuedAt order by issuedAt desc, lineId",
                Official.class)
            .setParameter("viewer", viewer)
            .setParameter("since", now.minus(CommunityDraft.WINDOW))
            .setParameter("now", now);
    if (!lines.isEmpty()) query.setParameter("lines", lines);
    return query.getResultList();
  }
}
