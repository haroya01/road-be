package com.haroya.road.config;

import com.haroya.road.common.logging.LogOutput;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
final class LogConfiguration {
  private final LogOutput output;

  LogConfiguration(Environment environment) {
    output = LogOutput.installed(environment.matchesProfiles("local"));
  }

  @Bean
  LogOutput logOutput() {
    return output;
  }

  @EventListener(ApplicationReadyEvent.class)
  void ready() {
    output.ready();
  }
}
