package com.haroya.road.device;

import static org.assertj.core.api.Assertions.*;

import com.haroya.road.common.ApiException;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ApplePolicyTest {
  @Test
  void productionOnlyRequiresBundleForApple() {
    for (String profile : java.util.List.of("prod", "production")) {
      var env =
          new MockEnvironment()
              .withProperty("MARK_PEPPER", java.util.UUID.randomUUID().toString())
              .withProperty("APPLE_BUNDLE_ID", "app.example");
      env.setActiveProfiles("local", profile);
      assertThatCode(() -> new AppleSecrets(env)).doesNotThrowAnyException();
      env.setProperty("APPLE_BUNDLE_ID", "");
      assertThatThrownBy(() -> new AppleSecrets(env))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Invalid Apple configuration");
    }
  }

  @Test
  void localUsesAppleOnlyWhenExplicitlyConfigured() {
    var env =
        new MockEnvironment()
            .withProperty("MARK_PEPPER", java.util.UUID.randomUUID().toString())
            .withProperty("APPLE_BUNDLE_ID", "app.example");
    assertThat(new AppleSecrets(env).base).isEmpty();
    env.setProperty("APPLE_BASE_URL", AppleSecrets.ISSUER);
    assertThat(new AppleSecrets(env).base).isEqualTo(AppleSecrets.ISSUER);
    env.setProperty("APPLE_BASE_URL", AppleSecrets.ISSUER + ".example");
    assertThatThrownBy(() -> new AppleSecrets(env)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void cleanupRunsEveryThirtySeconds() throws NoSuchMethodException {
    var schedule =
        AppleCleanup.class
            .getMethod("run")
            .getAnnotation(org.springframework.scheduling.annotation.Scheduled.class);
    assertThat(schedule.timeUnit().toSeconds(schedule.fixedDelay())).isEqualTo(30);
    assertThat(schedule.timeUnit().toSeconds(schedule.initialDelay())).isEqualTo(30);
  }

  @Test
  void limitResetsAfterOneMinute() {
    var limit = new AppleLimit(60);
    for (int i = 0; i < 60; i++) limit.check(Instant.EPOCH);
    assertThatThrownBy(() -> limit.check(Instant.EPOCH.plusSeconds(59)))
        .isInstanceOf(ApiException.class)
        .hasMessage("apple_limit");
    limit.check(Instant.EPOCH.plusSeconds(60));
  }
}
