package com.haroya.road.community;

import com.haroya.road.community.CommunityQuery.Filter;
import com.haroya.road.community.CommunityQuery.Visibility;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.moderation.api.ReportQuery;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class CommunityFeed {
  private static final int SIZE = 30;
  private final CommunityQuery query;
  private final BlockList blocks;
  private final ReportQuery reports;
  private final Clock clock;

  CommunityFeed(CommunityQuery query, BlockList blocks, ReportQuery reports, Clock clock) {
    this.query = query;
    this.blocks = blocks;
    this.reports = reports;
    this.clock = clock;
  }

  record Page(List<CommunityPost.Item> items, Long next, List<CommunityQuery.Official> official) {}

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  Page page(Viewer viewer, Long parent, Filter filter) {
    var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    var visibility =
        new Visibility(
            now,
            viewer.id(),
            blocks.hiddenBy(viewer),
            reports.reportedBy(viewer, Kind.COMMUNITY).stream().map(Long::valueOf).toList());
    UUID original = parent == null ? null : query.originalPoster(visibility, parent);
    var rows = query.posts(visibility, parent, filter, SIZE + 1);
    var posts = rows.subList(0, Math.min(rows.size(), SIZE));
    Long next = rows.size() > SIZE ? posts.getLast().id() : null;
    var ids = posts.stream().map(CommunityPost::id).toList();
    boolean aggregate = parent == null && !ids.isEmpty();
    Map<Long, CommunityQuery.Agreements> agreements =
        aggregate ? query.agreements(viewer.id(), ids) : Map.of();
    Map<Long, Long> replies = aggregate ? query.replyCounts(visibility, ids) : Map.of();
    var items =
        posts.stream()
            .map(
                p ->
                    p.item(
                        viewer.id(),
                        original,
                        agreements.get(p.id()),
                        replies.getOrDefault(p.id(), 0L)))
            .toList();
    return new Page(
        items,
        next,
        parent == null && filter.before() == null && !"murmur".equals(filter.kind())
            ? query.official(viewer.id(), filter.lines(), now)
            : List.of());
  }
}
