package com.haroya.road.community;

import com.haroya.road.community.CommunityPostRepository.Review;
import com.haroya.road.community.api.PostReview;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
class DatabasePostReview implements PostReview {
  private final CommunityPostRepository posts;

  DatabasePostReview(CommunityPostRepository posts) {
    this.posts = posts;
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<Detail> inspect(long id) {
    return posts.findReviewById(id).map(Review::detail);
  }

  @Override
  public Optional<Detail> lock(long id) {
    posts.lockParent(id);
    return posts.findLockedReviewById(id).map(Review::detail);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<UUID> author(long id) {
    return posts.author(id);
  }

  @Override
  public void setHidden(long id, boolean hidden) {
    if (posts.setHidden(id, hidden) != 1) throw CommunityError.NOT_FOUND.exception();
  }
}
