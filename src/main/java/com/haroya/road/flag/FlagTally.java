package com.haroya.road.flag;

import com.haroya.road.common.Tally;
import jakarta.persistence.EntityManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class FlagTally {
  @Bean
  Tally flagCount(EntityManager em) {
    return Tally.utc(em, 4, "사람 깃발", "PeopleFlag", "createdAt");
  }
}
