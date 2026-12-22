package com.haroya.road.community;

import com.haroya.road.common.Tally;
import jakarta.persistence.EntityManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class PostTally {
  @Bean
  Tally postCount(EntityManager em) {
    return Tally.instants(em, 3, "노선 글 (공개 중)", "CommunityPost", "createdAt");
  }
}
