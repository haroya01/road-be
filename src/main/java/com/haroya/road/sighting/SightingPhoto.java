package com.haroya.road.sighting;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

final class SightingPhoto {
  private static final int MAX_BYTES = 1_500_000;
  private static final int MAX_EDGE = 2048;
  private static final int THUMB_EDGE = 480;

  final byte[] jpeg;
  final byte[] thumbnail;

  private SightingPhoto(BufferedImage pixels) {
    int width = pixels.getWidth();
    int height = pixels.getHeight();
    jpeg = encode(render(pixels, width, height));
    double scale = (double) THUMB_EDGE / Math.max(width, height);
    thumbnail =
        scale >= 1
            ? jpeg
            : encode(
                render(
                    pixels,
                    Math.max(1, (int) Math.round(width * scale)),
                    Math.max(1, (int) Math.round(height * scale))));
  }

  static SightingPhoto prepare(MultipartFile photo) {
    if (photo.getSize() > MAX_BYTES) throw new MaxUploadSizeExceededException(MAX_BYTES);
    var reader = ImageIO.getImageReadersByFormatName("JPEG").next();
    try (var bytes = photo.getInputStream();
        var input = new MemoryCacheImageInputStream(bytes)) {
      reader.setInput(input, true, true);
      reader.addIIOReadWarningListener(
          (source, warning) -> {
            throw SightingError.PHOTO.exception();
          });
      if (reader.getWidth(0) > MAX_EDGE || reader.getHeight(0) > MAX_EDGE)
        throw new MaxUploadSizeExceededException(MAX_BYTES);
      return new SightingPhoto(reader.read(0));
    } catch (IOException | IllegalArgumentException e) {
      throw SightingError.PHOTO.exception();
    } finally {
      reader.dispose();
    }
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
    throw new MaxUploadSizeExceededException(MAX_BYTES);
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
