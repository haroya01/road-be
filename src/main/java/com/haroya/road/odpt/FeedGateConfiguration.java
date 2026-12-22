package com.haroya.road.odpt;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.handler.MappedInterceptor;

@Configuration(proxyBeanMethods = false)
class FeedGateConfiguration {
  @Bean
  MappedInterceptor feedGateInterceptor(FeedGate gate) {
    return new MappedInterceptor(FeedGate.PATHS, gate);
  }

  @Bean
  MappedInterceptor requiredFeedGateInterceptor(FeedGate gate) {
    return new MappedInterceptor(FeedGate.REQUIRED, gate.always());
  }
}
