package com.haroya.road.flag;

import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import tools.jackson.databind.JsonNode;

final class FlagJpeg {
  static final int MAX_BYTES = 1_500_000;
  private static final long MAX_PIXELS = 2048L * 2048;

  static byte[] prepare(JsonNode photo) {
    if (photo.isMissingNode() || photo.isNull()) return null;
    if (!photo.isString()) throw FlagError.PHOTO.exception();
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(photo.asString());
    } catch (IllegalArgumentException e) {
      throw FlagError.PHOTO.exception();
    }
    if (bytes.length > MAX_BYTES) throw new MaxUploadSizeExceededException(MAX_BYTES);
    var image = upright(decode(bytes), orientation(ByteBuffer.wrap(bytes)));
    var encoded = new ByteArrayOutputStream();
    try (var out = new MemoryCacheImageOutputStream(encoded)) {
      if (!ImageIO.write(image, "jpeg", out))
        throw new IllegalStateException("JPEG writer unavailable");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return encoded.toByteArray();
  }

  private static BufferedImage decode(byte[] bytes) {
    var reader = ImageIO.getImageReadersByFormatName("jpeg").next();
    try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
      reader.setInput(in, true, true);
      reader.addIIOReadWarningListener(
          (source, warning) -> {
            throw FlagError.PHOTO.exception();
          });
      if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS)
        throw new MaxUploadSizeExceededException(MAX_PIXELS);
      return reader.read(0);
    } catch (IOException | IllegalArgumentException e) {
      throw FlagError.PHOTO.exception();
    } finally {
      reader.dispose();
    }
  }

  private static int orientation(ByteBuffer jpeg) {
    jpeg.position(2);
    while (jpeg.remaining() >= 4 && jpeg.get() == (byte) 0xff) {
      int marker = Byte.toUnsignedInt(jpeg.get());
      if (marker == 0xff) {
        jpeg.position(jpeg.position() - 1);
        continue;
      }
      if (marker == 0xda || marker == 0xd9) break;
      int length = Short.toUnsignedInt(jpeg.getShort()) - 2;
      if (length < 0 || length > jpeg.remaining()) break;
      int start = jpeg.position();
      if (marker == 0xe1
          && length >= 14
          && jpeg.getInt(start) == 0x45786966
          && jpeg.getShort(start + 4) == 0) {
        return tiffOrientation(jpeg.slice(start + 6, length - 6));
      }
      jpeg.position(start + length);
    }
    return 1;
  }

  private static int tiffOrientation(ByteBuffer tiff) {
    short order = tiff.getShort();
    if (order == 0x4949) tiff.order(ByteOrder.LITTLE_ENDIAN);
    else if (order != 0x4d4d) return 1;
    if (tiff.getShort() != 42) return 1;
    int offset = tiff.getInt();
    if (offset < 8 || offset > tiff.limit() - 2) return 1;
    int count = Short.toUnsignedInt(tiff.getShort(offset));
    int entry = offset + 2;
    for (int i = 0; i < count && entry + 12 <= tiff.limit(); i++, entry += 12) {
      if (tiff.getShort(entry) == 0x112
          && tiff.getShort(entry + 2) == 3
          && tiff.getInt(entry + 4) == 1) {
        int value = tiff.getShort(entry + 8);
        if (value >= 1 && value <= 8) return value;
      }
    }
    return 1;
  }

  private static BufferedImage upright(BufferedImage image, int orientation) {
    int w = image.getWidth();
    int h = image.getHeight();
    var transform =
        switch (orientation) {
          case 2 -> new AffineTransform(-1, 0, 0, 1, w, 0);
          case 3 -> new AffineTransform(-1, 0, 0, -1, w, h);
          case 4 -> new AffineTransform(1, 0, 0, -1, 0, h);
          case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
          case 6 -> new AffineTransform(0, 1, -1, 0, h, 0);
          case 7 -> new AffineTransform(0, -1, -1, 0, h, w);
          case 8 -> new AffineTransform(0, -1, 1, 0, 0, w);
          default -> new AffineTransform();
        };
    var result =
        new BufferedImage(
            orientation >= 5 ? h : w, orientation >= 5 ? w : h, BufferedImage.TYPE_INT_RGB);
    var graphics = result.createGraphics();
    try {
      graphics.drawImage(image, transform, null);
    } finally {
      graphics.dispose();
    }
    return result;
  }
}
