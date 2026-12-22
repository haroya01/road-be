package com.haroya.road.odpt;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
class OdptConfiguration {
  @Bean
  OdptClient odptClient(ObjectMapper mapper) {
    return new OdptClient(
        mapper,
        "https://api.odpt.org/api/v4",
        "https://api-challenge.odpt.org/api/v4",
        Duration.ofSeconds(4));
  }

  @Bean
  OdptRelay odptRelay(
      Clock clock,
      ObjectMapper mapper,
      @Value("${ODPT_CHALLENGE_OPERATORS:Keio}") String challenges,
      OdptClient client,
      FeedStore store,
      @Value("${ODPT_TOKEN:}") String token,
      @Value("${ODPT_CHALLENGE_TOKEN:}") String challenge,
      @Value("${ODPT_CHALLENGE_TOKEN_FILE:}") String file,
      @Value("${odpt.operators:}") String operators)
      throws IOException {
    return new OdptRelay(
        clock,
        client,
        store,
        new OdptTokens(token, challenge, file),
        Operator.select(mapper, operators, challenges));
  }
}
