package com.haroya.road.note;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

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
      return new CardImage(render(reader.read(0), width, height));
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
        render(
            pixels,
            Math.max(1, (int) Math.round(width * scale)),
            Math.max(1, (int) Math.round(height * scale))));
  }

  private static BufferedImage render(BufferedImage source, int width, int height) {
    var target = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    var graphics = target.createGraphics();
    try {
      graphics.setRenderingHint(
          RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
      graphics.drawImage(source, 0, 0, width, height, null);
    } finally {
      graphics.dispose();
    }
    return target;
  }

  private static byte[] encode(BufferedImage image) {
    for (float quality : new float[] {0.85f, 0.60f, 0.35f, 0.20f}) {
      byte[] bytes = encode(image, quality);
      if (bytes.length <= MAX_BYTES) return bytes;
    }
    throw new IllegalArgumentException("encoded JPEG too large");
  }

  private static byte[] encode(BufferedImage image, float quality) {
    var writer = ImageIO.getImageWritersByFormatName("JPEG").next();
    var bytes = new ByteArrayOutputStream();
    try (var output = new MemoryCacheImageOutputStream(bytes)) {
      writer.setOutput(output);
      var params = writer.getDefaultWriteParam();
      params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
      params.setCompressionQuality(quality);
      writer.write(null, new IIOImage(image, null, null), params);
    } catch (IOException e) {
      throw new IllegalStateException("cannot encode JPEG", e);
    } finally {
      writer.dispose();
    }
    return bytes.toByteArray();
  }
}
