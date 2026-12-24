package com.haroya.road.catalog.fixture;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;

public final class CardBundles {
  public static String card(String id, String name) {
    return """
        {"id":"%s","name":"%s","prefecture":"北海道","line":"e9985d8775","stations":["s000044"],
         "lat":43.9584,"lon":144.353,"lead":"海まで20メートルの駅","body":"1924年に開業した釧網線の駅。",
         "photo":{"author":"someone","license":"Public domain","page":"https://example.invalid/photo","front":true}}
        """
        .formatted(id, name);
  }

  public static byte[] jpeg(int width, int height, int color) {
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    graphics.setColor(new java.awt.Color(color));
    graphics.fillRect(0, 0, width, height);
    graphics.dispose();
    var out = new ByteArrayOutputStream();
    try {
      ImageIO.write(image, "jpg", out);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    return out.toByteArray();
  }

  public static Map<String, byte[]> files(String id, String name, int color) {
    var files = new LinkedHashMap<String, byte[]>();
    files.put("cards.json", ("[" + card(id, name) + "]").getBytes(UTF_8));
    files.put(id + ".jpg", jpeg(96, 72, color));
    files.put(id + "-front.jpg", jpeg(74, 160, color));
    return files;
  }

  public static byte[] zip(Map<String, byte[]> files) {
    var out = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(out)) {
      for (var file : files.entrySet()) {
        zip.putNextEntry(new ZipEntry(file.getKey()));
        zip.write(file.getValue());
      }
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    return out.toByteArray();
  }

  private CardBundles() {}
}
