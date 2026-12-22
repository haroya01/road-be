package com.haroya.road.community;

import com.haroya.road.community.api.PostErasure;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class ExpiredPosts {
  private final PostErasure posts;
  private final TransactionTemplate transaction;
  private final Clock clock;

  ExpiredPosts(PostErasure posts, PlatformTransactionManager manager, Clock clock) {
    this.posts = posts;
    this.clock = clock;
    transaction = new TransactionTemplate(manager);
    transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
  }

  @Scheduled(initialDelay = 10, fixedDelay = 60, timeUnit = TimeUnit.MINUTES)
  void run() {
    var before = clock.instant().minus(Duration.ofHours(1));
    while (transaction.execute(status -> posts.expire(before)) > 0) {}
  }
}
