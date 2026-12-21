package com.haroya.road.find;

import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class ChallengeCleanup {
  private final Challenges challenges;

  ChallengeCleanup(Challenges challenges) {
    this.challenges = challenges;
  }

  @Scheduled(initialDelay = 3, fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
  void run() {
    challenges.deleteExpired();
  }
}
