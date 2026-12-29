package com.haroya.road.note;

import com.haroya.road.common.Jpeg;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

final class CardImage {
  static final int MAX_BYTES = 1_500_000;
  private static final long MAX_PIXELS = 2048L * 2048;
  private static final int THUMB_EDGE = 320;

  private final BufferedImage pixels;

  private CardImage(BufferedImage pixels) {
    this.pixels = pixels;
  }

  static CardImage decode(byte[] data) {
    var reader = ImageIO.getImageReadersByFormatName("JPEG").next();
    try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
      reader.setInput(input, true, true);
      reader.addIIOReadWarningListener(
          (source, warning) -> {
            throw new IllegalArgumentException("damaged JPEG");
          });
      int width = reader.getWidth(0);
      int height = reader.getHeight(0);
      if ((long) width * height > MAX_PIXELS) throw new IllegalArgumentException("too many pixels");
      return new CardImage(Jpeg.render(reader.read(0), width, height));
    } catch (IOException e) {
      throw new IllegalArgumentException("invalid JPEG");
    } finally {
      reader.dispose();
    }
  }

  byte[] jpeg() {
    return encode(pixels);
  }

  byte[] thumbnail() {
    int width = pixels.getWidth();
    int height = pixels.getHeight();
    double scale = Math.min(1.0, (double) THUMB_EDGE / Math.max(width, height));
    return encode(
        Jpeg.render(
            pixels,
            Math.max(1, (int) Math.round(width * scale)),
            Math.max(1, (int) Math.round(height * scale))));
  }

  private static byte[] encode(BufferedImage image) {
    return Jpeg.encode(image, MAX_BYTES)
        .orElseThrow(() -> new IllegalArgumentException("encoded JPEG too large"));
  }
}
