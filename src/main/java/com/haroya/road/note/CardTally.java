package com.haroya.road.note;

import com.haroya.road.common.Tally;
import jakarta.persistence.EntityManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class CardTally {
  @Bean
  Tally cardCount(EntityManager em) {
    return Tally.utc(em, 2, "공유한 카드", "Card", "publishAt");
  }
}
