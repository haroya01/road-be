package com.haroya.road.flag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.common.ApiException;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.node.StringNode;

class FlagJpegTest {
  @ParameterizedTest
  @CsvSource({"1,0,0", "2,1,0", "3,1,1", "4,0,1", "5,0,0", "6,1,0", "7,1,1", "8,0,1"})
  void bakesOrientationIntoPixels(int orientation, int right, int bottom) throws Exception {
    byte[] original = sample("jpeg");
    var bytes = new ByteArrayOutputStream();
    bytes.write(original, 0, 2);
    bytes.write(
        HexFormat.of()
            .parseHex(
                "ffe100224578696600004d4d002a0000000800010112000300000001000"
                    + orientation
                    + "000000000000"));
    bytes.write(original, 2, original.length - 2);
    var image = ImageIO.read(new ByteArrayInputStream(prepare(bytes.toByteArray())));
    assertThat(image.getWidth()).isEqualTo(orientation < 5 ? 64 : 32);
    assertThat(image.getHeight()).isEqualTo(orientation < 5 ? 32 : 64);
    for (int x = 0; x < 2; x++) {
      for (int y = 0; y < 2; y++) {
        int rgb = image.getRGB(8 + x * (image.getWidth() - 16), 8 + y * (image.getHeight() - 16));
        assertThat(new Color(rgb).getRed() > 128).isEqualTo(x == right && y == bottom);
      }
    }
  }

  @Test
  void rejectsPngAndTruncatedJpeg() throws Exception {
    byte[] jpeg = sample("jpeg");
    assertThatThrownBy(() -> prepare(sample("png"))).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> prepare(Arrays.copyOf(jpeg, jpeg.length - 10)))
        .isInstanceOf(ApiException.class);
  }

  private static byte[] sample(String format) throws Exception {
    var image = new BufferedImage(64, 32, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    graphics.setColor(Color.WHITE);
    graphics.fillRect(0, 0, 32, 16);
    graphics.dispose();
    var bytes = new ByteArrayOutputStream();
    ImageIO.write(image, format, bytes);
    return bytes.toByteArray();
  }

  private static byte[] prepare(byte[] bytes) {
    return FlagJpeg.prepare(StringNode.valueOf(Base64.getEncoder().encodeToString(bytes)));
  }
}
