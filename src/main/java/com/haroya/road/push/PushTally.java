package com.haroya.road.push;

import com.haroya.road.common.Tally;
import jakarta.persistence.EntityManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class PushTally {
  @Bean
  Tally pushCount(EntityManager em) {
    return Tally.instants(em, 7, "알림 켠 폰", "PushDevice", "updatedAt");
  }
}
