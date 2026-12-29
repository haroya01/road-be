package com.haroya.road.note;

import static com.haroya.road.note.CardMetaTest.STATION;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.haroya.road.note.CardUpload.Part;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CardUploadTest {
  private static final String PHOTOS = STATION.replace("showPhotos\":false", "showPhotos\":true");
  private static final byte[] EXIF =
      HexFormat.of()
          .parseHex(
              "ffe1003445786966000049492a0008000000010025880400010000001a00000000000000"
                  + "010001000200020000004e00000000000000");
  private static final byte[] COMMENT = HexFormat.of().parseHex("fffe000647505321");

  @Test
  void requiresExactlyOneMetaAndFrontWithNoClientThumbnail() throws IOException {
    Part meta = meta(STATION);
    Part front = front(jpeg(8, 4));
    reject(meta);
    reject(front);
    reject(meta, meta, front);
    reject(meta, front, front);
    reject(meta, front, new Part("thumb", front.bytes));
    reject(meta, front, new Part("backPhoto", front.bytes));
    reject(meta, front(new byte[0]));
  }

  @Test
  void photoFreeCoverStillProducesFullImageAndProportionalThumbnail() throws IOException {
    byte[] original = tagged(1080, 1920);
    assertThat(original).containsSequence(EXIF).containsSequence(COMMENT);
    CardUpload card = prepare(front(original), meta(STATION));
    assertThat(card.meta.showPhotos()).isFalse();
    assertThat(card.backPhotos).isEmpty();
    assertClean(card.image, 1080, 1920);
    assertClean(card.thumb, 180, 320);
  }

  @Test
  void allowsPhotoConsentForCoverAloneAndNeverEnlarges() throws IOException {
    CardUpload card = prepare(meta(PHOTOS), front(jpeg(8, 4)));
    assertThat(card.meta.showPhotos()).isTrue();
    assertThat(card.backPhotos).isEmpty();
    assertClean(card.thumb, 8, 4);
  }

  @Test
  void keepsTwelveBackPhotosInOrderAndRejectsTheThirteenth() throws IOException {
    var parts = new ArrayList<Part>();
    parts.add(meta(count(PHOTOS, 12)));
    parts.add(front(jpeg(8, 4)));
    for (int i = 0; i < 12; i++) parts.add(back(tagged(10 + i, 7)));
    CardUpload card = prepare(parts.toArray(Part[]::new));
    assertThat(card.backPhotos).hasSize(12);
    for (int i = 0; i < 12; i++) assertClean(card.backPhotos.get(i), 10 + i, 7);
    parts.set(0, meta(count(PHOTOS, 13)));
    parts.add(back(jpeg(10, 7)));
    reject(parts.toArray(Part[]::new));
  }

  @Test
  void requiresConsentAndMatchingCountBeforeReadingBacks() throws IOException {
    Part front = front(jpeg(8, 4));
    Part back = back(jpeg(6, 4));
    reject(meta(count(STATION, 1)), front, back);
    reject(meta(count(STATION, 0)), front);
    reject(meta(PHOTOS), front, back);
    reject(meta(count(PHOTOS, 2)), front, back);
    reject(meta(count(PHOTOS, 1)), front);
    reject(meta(count(PHOTOS, -1)), front);
    reject(meta(count(PHOTOS, 1)), front, back(new byte[0]));
    reject(meta(count(PHOTOS, 1)), front, back(new byte[] {1, 2}));
    assertThat(prepare(meta(count(PHOTOS, 0)), front).backPhotos).isEmpty();
  }

  @Test
  void enforcesByteLimitOnEveryImage() throws IOException {
    byte[] small = jpeg(8, 4);
    byte[] exact = Arrays.copyOf(small, 1_500_000);
    byte[] over = Arrays.copyOf(small, 1_500_001);
    Part meta = meta(count(PHOTOS, 1));
    CardUpload card = prepare(meta, front(exact), back(exact));
    assertThat(card.image.length).isLessThan(exact.length);
    assertThat(card.backPhotos.getFirst().length).isLessThan(exact.length);
    reject(meta, front(over), back(small));
    reject(meta, front(small), back(over));
  }

  @Test
  void boundsMetadataSeparatelyFromPhotos() throws IOException {
    Part front = front(jpeg(8, 4));
    String json = STATION + " ".repeat(65_536 - STATION.getBytes(UTF_8).length);
    assertThat(prepare(meta(json), front).meta.kind()).isEqualTo("station");
    reject(meta(json + " "), front);
  }

  @Test
  void keepsReencodedPhotosWithinTheByteLimit() throws IOException {
    var image = new BufferedImage(2048, 2048, BufferedImage.TYPE_INT_RGB);
    var random = new Random(23);
    for (int y = 0; y < 2048; y++) {
      for (int x = 0; x < 2048; x++) image.setRGB(x, y, random.nextInt());
    }
    var bytes = new ByteArrayOutputStream();
    var writer = ImageIO.getImageWritersByFormatName("JPEG").next();
    try (var output = new MemoryCacheImageOutputStream(bytes)) {
      writer.setOutput(output);
      var params = writer.getDefaultWriteParam();
      params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
      params.setCompressionQuality(0.35f);
      writer.write(null, new IIOImage(image, null, null), params);
    } finally {
      writer.dispose();
    }
    assertThat(bytes.size()).isLessThanOrEqualTo(1_500_000);
    CardUpload card = prepare(meta(PHOTOS), front(bytes.toByteArray()));
    assertThat(card.image.length).isLessThanOrEqualTo(1_500_000);
    assertThat(ImageIO.read(new ByteArrayInputStream(card.image)).getHeight()).isEqualTo(2048);
  }

  @Test
  void rejectsOtherFormatsCorruptionAndTruncation() throws IOException {
    var png = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(8, 4, BufferedImage.TYPE_INT_RGB), "png", png);
    reject(meta(STATION), front(png.toByteArray()));
    reject(meta(STATION), front(new byte[] {-1, -40, 1, 2, -1, -39}));
    byte[] image = jpeg(256, 256);
    reject(meta(STATION), front(Arrays.copyOf(image, image.length - 2)));
    byte[] broken = Arrays.copyOf(image, image.length - 100);
    broken[broken.length - 2] = -1;
    broken[broken.length - 1] = -39;
    reject(meta(STATION), front(broken));
  }

  @ParameterizedTest
  @CsvSource({"2049,1,320,1", "1,2049,1,320"})
  void checksTotalPixelsEvenWhenOneEdgeExceeds2048(
      int width, int height, int thumbWidth, int thumbHeight) throws IOException {
    var card = prepare(meta(STATION), front(jpeg(width, height)));
    assertClean(card.image, width, height);
    assertClean(card.thumb, thumbWidth, thumbHeight);
  }

  @Test
  void acceptsPixelLimit() throws IOException {
    assertClean(prepare(meta(STATION), front(jpeg(2048, 2048))).image, 2048, 2048);
  }

  @ParameterizedTest
  @CsvSource({"1985,2113", "60000,60000"})
  void rejectsOversizeBeforeDecodingEvenIfPixelCountOverflowsInt(int width, int height)
      throws IOException {
    byte[] image = jpeg(8, 8);
    int frame = new String(image, ISO_8859_1).indexOf("\u00ff\u00c0");
    assertThat(frame).isPositive();
    java.nio.ByteBuffer.wrap(image, frame + 5, 4).putShort((short) height).putShort((short) width);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> prepare(meta(STATION), front(image)))
        .withMessageContaining("pixel");
    reject(meta(count(PHOTOS, 1)), front(jpeg(8, 8)), back(image));
  }

  private static void assertClean(byte[] data, int width, int height) throws IOException {
    assertThat(new String(data, ISO_8859_1))
        .startsWith("\u00ff\u00d8")
        .doesNotContain("\u00ff\u00e1", "\u00ff\u00fe", "Exif", "GPS!");
    BufferedImage image = ImageIO.read(new ByteArrayInputStream(data));
    assertThat(image.getWidth()).isEqualTo(width);
    assertThat(image.getHeight()).isEqualTo(height);
  }

  private static byte[] tagged(int width, int height) throws IOException {
    byte[] image = jpeg(width, height);
    var bytes = new ByteArrayOutputStream();
    bytes.write(image, 0, 20);
    bytes.write(EXIF);
    bytes.write(COMMENT);
    bytes.write(image, 20, image.length - 20);
    return bytes.toByteArray();
  }

  private static byte[] jpeg(int width, int height) throws IOException {
    var bytes = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "jpeg", bytes);
    return bytes.toByteArray();
  }

  private static Part meta(String json) {
    return new Part("meta", json.getBytes(UTF_8));
  }

  private static Part front(byte[] bytes) {
    return new Part("image", bytes);
  }

  private static Part back(byte[] bytes) {
    return new Part("backPhotos", bytes);
  }

  private static String count(String json, int n) {
    return json.replace("}", ",\"backPhotoCount\":" + n + "}");
  }

  private static CardUpload prepare(Part... parts) {
    return CardUpload.prepare(List.of(parts));
  }

  private static void reject(Part... parts) {
    assertThatIllegalArgumentException().isThrownBy(() -> prepare(parts));
  }
}
