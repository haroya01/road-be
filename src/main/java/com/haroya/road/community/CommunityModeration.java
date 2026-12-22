package com.haroya.road.community;

import com.haroya.road.community.api.PostErasure;
import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.DeviceLifecycle;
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
  private final DeviceLifecycle lifecycle;
  private final PostErasure erasure;

  CommunityModeration(
      PostErasure erasure,
      DeviceLifecycle lifecycle,
      CommunityPostRepository posts,
      CommunityBlockRepository anonymousBlocks,
      BlockList blocks,
      ReportIntake reports,
      Clock clock) {
    this.erasure = erasure;
    this.lifecycle = lifecycle;
    this.posts = posts;
    this.anonymousBlocks = anonymousBlocks;
    this.blocks = blocks;
    this.reports = reports;
    this.clock = clock;
  }

  void delete(CurrentDevice device, long id) {
    var post = lockActive(id);
    if (!post.author().equals(device.id())) throw CommunityError.FORBIDDEN.exception();
    erasure.preserveThread(id);
    posts.delete(post);
  }

  void block(CurrentDevice device, long id) {
    var author = posts.author(id).orElseThrow(CommunityError.NOT_FOUND::exception);
    if (author.equals(device.id())) throw CommunityError.BLOCK_TARGET.exception();
    if (!lifecycle.lockAuthor(device, author)) throw CommunityError.NOT_FOUND.exception();
    lockActive(id);
    if (!anonymousBlocks.exists(device.id(), author)) {
      anonymousBlocks.insert(new CommunityBlock(device.id(), author));
    }
  }

  void report(CurrentDevice device, long id, String reason) {
    if (!REASONS.contains(reason)) throw CommunityError.REPORT_REASON.exception();
    lifecycle.requireActive(device.id());
    var parent = posts.lockParent(id);
    var post = lockActive(id);
    parent.ifPresent(root -> root.requireVisible(clock.instant()));
    var author = post.author();
    if (author.equals(device.id())) throw CommunityError.REPORT_TARGET.exception();
    if (blocks.hiddenBy(new Viewer(device.id(), device.mark())).contains(author)
        || anonymousBlocks.exists(device.id(), author)) throw CommunityError.NOT_FOUND.exception();
    if (reports.accept(device.id(), ReportIntake.Kind.COMMUNITY, Long.toString(id), reason, null))
      post.hide();
  }

  private CommunityPost lockActive(long id) {
    var post = posts.lock(id).orElseThrow(CommunityError.NOT_FOUND::exception);
    post.requireActive(clock.instant());
    return post;
  }
}
