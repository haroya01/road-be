package com.haroya.road.sighting;

import com.haroya.road.common.Jpeg;
import java.awt.image.BufferedImage;
import java.io.IOException;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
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
    jpeg = encode(Jpeg.render(pixels, width, height));
    double scale = (double) THUMB_EDGE / Math.max(width, height);
    thumbnail =
        scale >= 1
            ? jpeg
            : encode(
                Jpeg.render(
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

  private static byte[] encode(BufferedImage image) {
    return Jpeg.encode(image, MAX_BYTES)
        .orElseThrow(() -> new MaxUploadSizeExceededException(MAX_BYTES));
  }
}
