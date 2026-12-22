package com.haroya.road.sighting;

import com.haroya.road.common.Tally;
import jakarta.persistence.EntityManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class SightingTally {
  @Bean
  Tally sightingCount(EntityManager em) {
    return Tally.instants(em, 5, "차량 사진", "Sighting", "submittedAt");
  }
}
