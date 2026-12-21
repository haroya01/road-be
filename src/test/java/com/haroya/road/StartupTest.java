package com.haroya.road;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class StartupTest {
  @Test
  void startupFailureStopsWithoutRethrowing(CapturedOutput output) {
    assertThat(RoadApplication.start(() -> {})).isZero();
    assertThat(
            RoadApplication.start(
                () -> {
                  throw new IllegalStateException("private-note");
                }))
        .isNotZero();
    assertThat(
            RoadApplication.start(
                () -> {
                  throw new LinkageError("private-note");
                }))
        .isNotZero();
    assertThat(output.getErr()).isEmpty();
  }
}
