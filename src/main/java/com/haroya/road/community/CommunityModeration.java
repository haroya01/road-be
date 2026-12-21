package com.haroya.road.community;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.moderation.api.ReportIntake;
import java.time.Clock;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
class CommunityModeration {
  private static final Set<String> REASONS = Set.of("spam", "abuse", "personal", "other");
  private final CommunityPostRepository posts;
  private final CommunityBlockRepository anonymousBlocks;
  private final BlockList blocks;
  private final ReportIntake reports;
  private final Clock clock;

  CommunityModeration(
      CommunityPostRepository posts,
      CommunityBlockRepository anonymousBlocks,
      BlockList blocks,
      ReportIntake reports,
      Clock clock) {
    this.posts = posts;
    this.anonymousBlocks = anonymousBlocks;
    this.blocks = blocks;
    this.reports = reports;
    this.clock = clock;
  }

  void delete(CurrentDevice device, long id) {
    var post = lock(id);
    if (!post.author().equals(device.id())) throw CommunityError.FORBIDDEN.exception();
    posts.delete(post);
  }

  void block(CurrentDevice device, long id) {
    var author = lock(id).author();
    if (author.equals(device.id())) throw CommunityError.BLOCK_TARGET.exception();
    if (!anonymousBlocks.exists(device.id(), author)) {
      anonymousBlocks.insert(new CommunityBlock(device.id(), author));
    }
  }

  void report(CurrentDevice device, long id, String reason) {
    if (!REASONS.contains(reason)) throw CommunityError.REPORT_REASON.exception();
    var author = lock(id).author();
    if (author.equals(device.id())) throw CommunityError.REPORT_TARGET.exception();
    if (blocks.hiddenBy(new Viewer(device.id(), device.mark())).contains(author)
        || anonymousBlocks.exists(device.id(), author)) throw CommunityError.NOT_FOUND.exception();
    reports.accept(device.id(), ReportIntake.Kind.COMMUNITY, Long.toString(id), reason, null);
  }

  private CommunityPost lock(long id) {
    var post = posts.lock(id).orElseThrow(CommunityError.NOT_FOUND::exception);
    post.requireVisible(clock.instant());
    return post;
  }
}
