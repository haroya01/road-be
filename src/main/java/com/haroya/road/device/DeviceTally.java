package com.haroya.road.device;

import com.haroya.road.common.Tally;
import jakarta.persistence.EntityManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class DeviceTally {
  @Bean
  Tally deviceCount(EntityManager em) {
    return Tally.utc(em, 1, "가입자", "Device", "createdAt");
  }
}
