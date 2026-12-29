package com.haroya.road.common;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Optional;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageOutputStream;

public final class Jpeg {
  private Jpeg() {}

  public static BufferedImage render(BufferedImage source, int width, int height) {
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

  public static Optional<byte[]> encode(BufferedImage image, int maxBytes) {
    for (float quality : new float[] {0.85f, 0.60f, 0.35f, 0.20f}) {
      byte[] bytes = encode(image, quality);
      if (bytes.length <= maxBytes) return Optional.of(bytes);
    }
    return Optional.empty();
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
