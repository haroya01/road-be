package com.haroya.road.moderation;

import com.haroya.road.common.Tally;
import jakarta.persistence.EntityManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ReportTally {
  @Bean
  Tally reportCount(EntityManager em) {
    return Tally.utc(em, 6, "신고", "Report", "createdAt");
  }
}
