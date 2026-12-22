package com.haroya.road.odpt;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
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
  FeedPolicy feedPolicy(Environment environment) {
    boolean local = environment.matchesProfiles("local & !prod & !production");
    var until = LocalDate.parse(environment.getProperty("road.odpt.challenge-until", "2027-03-12"));
    return new FeedPolicy(
        local && environment.getProperty("road.odpt.once", Boolean.class, true),
        until.plusDays(1).atStartOfDay(ServiceDay.TOKYO).toInstant());
  }

  @Bean
  OdptTokens odptTokens(
      @Value("${ODPT_TOKEN:}") String token,
      @Value("${ODPT_CHALLENGE_TOKEN:}") String challenge,
      @Value("${ODPT_CHALLENGE_TOKEN_FILE:}") String file,
      @Value("${ODPT_TOKEN_FILE:}") String standardFile) {
    return new OdptTokens(token, challenge, standardFile, file);
  }

  @Bean
  OdptRelay odptRelay(
      Clock clock,
      ObjectMapper mapper,
      Environment environment,
      FeedPolicy policy,
      OdptClient client,
      FeedStore store,
      OdptTokens tokens,
      @Value("${odpt.operators:}") String operators)
      throws IOException {
    return new OdptRelay(
        clock,
        client,
        store,
        tokens,
        Operator.select(mapper, operators, environment.getProperty("ODPT_CHALLENGE_OPERATORS")),
        policy);
  }
}

record FeedPolicy(boolean once, Instant challengeEnd) {
  static final Instant STATION_END =
      LocalDate.of(2027, 3, 13).atStartOfDay(ServiceDay.TOKYO).toInstant();

  Instant stationEnd() {
    return FeedTime.earlier(STATION_END, challengeEnd);
  }

  boolean allows(Operator operator, Instant now) {
    return !operator.challenge() || now.isBefore(challengeEnd);
  }
}
