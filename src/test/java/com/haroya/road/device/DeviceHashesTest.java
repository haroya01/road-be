package com.haroya.road.device;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class DeviceHashesTest {
  private static final UUID ID = UUID.fromString("00000000-0000-4000-8000-000000000001");

  @Test
  void hashesCanonicalUuidTextAsSha256() {
    assertThat(HexFormat.of().formatHex(DeviceHashes.tokenHash(ID)))
        .isEqualTo("11e594f481958c10e3015d0bf0447a22f068a8a647f475df15ce2c7ab4b8f3f1");
  }

  @Test
  void markDependsOnlyOnPepperAndId() {
    DeviceHashes hashes = new DeviceHashes("test-only");
    assertThat(hashes.mark(ID)).isEqualTo("2c2d321a555d7b70");
    assertThat(new DeviceHashes("another-test").mark(ID)).isNotEqualTo(hashes.mark(ID));
    assertThat(hashes.mark(UUID.randomUUID())).isNotEqualTo(hashes.mark(ID));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "  "})
  void productionCannotStartWithoutPepper(String value) {
    try (var context = new AnnotationConfigApplicationContext()) {
      context.getEnvironment().setActiveProfiles("prod");
      context
          .getBeanFactory()
          .registerSingleton(
              "systemEnvironment", value == null ? Map.of() : Map.of("MARK_PEPPER", value));
      context.register(DeviceHashes.class);
      assertThatThrownBy(context::refresh)
          .isInstanceOf(BeanCreationException.class)
          .hasRootCauseMessage("MARK_PEPPER is required");
    }
  }
}
