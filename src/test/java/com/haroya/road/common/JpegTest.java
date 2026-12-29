package com.haroya.road.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;

class JpegTest {
  @Test
  void encodingAcceptsTheExactLimitAndCanExhaustAllQualityLevels() {
    var image = new BufferedImage(16, 8, BufferedImage.TYPE_INT_RGB);
    byte[] encoded = Jpeg.encode(image, 1_500_000).orElseThrow();
    assertThat(Jpeg.encode(image, encoded.length).orElseThrow()).isEqualTo(encoded);
    assertThat(Jpeg.encode(image, 1)).isEmpty();
  }
}
