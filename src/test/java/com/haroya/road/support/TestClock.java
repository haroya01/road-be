package com.haroya.road.support;

import java.time.Instant;
import java.time.InstantSource;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.test.context.junit.jupiter.SpringExtension;

public final class TestClock implements InstantSource {
  private volatile InstantSource source = InstantSource.system();

  public void set(Instant instant) {
    source = InstantSource.fixed(instant);
  }

  @Override
  public Instant instant() {
    return source.instant();
  }

  static class Reset implements AfterEachCallback {
    @Override
    public void afterEach(ExtensionContext context) {
      SpringExtension.getApplicationContext(context).getBean(TestClock.class).source =
          InstantSource.system();
    }
  }
}
