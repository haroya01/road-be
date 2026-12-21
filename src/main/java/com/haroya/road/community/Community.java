package com.haroya.road.community;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.api.ReportQuery;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
class Community {
  private final CommunityPostRepository posts;
  private final BlockList blocks;
  private final ReportQuery reports;
  private final Clock clock;

  Community(CommunityPostRepository posts, BlockList blocks, ReportQuery reports, Clock clock) {
    this.posts = posts;
    this.blocks = blocks;
    this.reports = reports;
    this.clock = clock;
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  CommunityPost.Item publish(CurrentDevice device, Long parentId, JsonNode request) {
    CommunityPost parent =
        parentId == null ? null : lockParent(new Viewer(device.id(), device.mark()), parentId);
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    if (parent != null) parent.requireVisible(now);
    CommunityDraft draft = CommunityDraft.from(request, now);
    if (parent != null) parent.requireThread(draft);
    long number =
        posts
            .findFirstByDeviceIdOrderByPostNumberDesc(device.id())
            .map(last -> last.next(now))
            .orElse(1L);
    var post = new CommunityPost(device.id(), number, draft, parent, now);
    try {
      return posts.saveAndFlush(post).published(parent);
    } catch (DataIntegrityViolationException e) {
      if (e.getCause() instanceof ConstraintViolationException violation
          && violation.getErrorCode() == 1062
          && "community_posts.community_posts_device_number"
              .equals(violation.getConstraintName())) {
        throw CommunityError.COOLDOWN.exception();
      }
      throw e;
    }
  }

  private CommunityPost lockParent(Viewer viewer, long id) {
    var author =
        posts.unblockedAuthor(id, viewer.id()).orElseThrow(CommunityError.NOT_FOUND::exception);
    if (blocks.hiddenBy(viewer).contains(author)
        || reports.reportedBy(viewer, ReportIntake.Kind.COMMUNITY).contains(Long.toString(id))) {
      throw CommunityError.NOT_FOUND.exception();
    }
    return posts.lock(id).orElseThrow(CommunityError.NOT_FOUND::exception);
  }
}
