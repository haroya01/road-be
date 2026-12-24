package com.haroya.road.catalog;

import com.haroya.road.catalog.api.CatalogCard;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

final class CatalogBundle {
  interface Store {
    void put(String code, String hash, byte[] jpeg);
  }

  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(
              DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
              DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
              DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
          .build();
  private static final int MAX_CARDS = 30;
  private static final int MAX_LIST = 262_144;
  private static final int MAX_PHOTO = 1_500_000;
  private static final long MAX_PIXELS = 2048L * 2048;
  private static final String FRONT = "-front";
  private static final Pattern ID = Pattern.compile("[A-Za-z0-9-]{1,32}");
  private static final Pattern LINE = Pattern.compile("[0-9a-f]{10}");
  private static final Pattern STATION = Pattern.compile("s[0-9]{6}");
  private static final Pattern GRAPHEME = Pattern.compile("\\X");

  private final Store store;
  private final Map<String, String> pictures = new HashMap<>();
  private final Map<String, String> covers = new HashMap<>();

  private CatalogBundle(Store store) {
    this.store = store;
  }

  static List<CatalogCard> read(InputStream in, Store store) throws IOException {
    return new CatalogBundle(store).read(in);
  }

  // cards.json comes first, so nothing is stored for a bundle whose cards are refused.
  private List<CatalogCard> read(InputStream in) throws IOException {
    try (var zip = new ZipInputStream(in)) {
      var first = zip.getNextEntry();
      if (first == null || !first.getName().equals("cards.json"))
        throw new IllegalArgumentException("cards.json must come first");
      var cards = cards(bytes(zip, MAX_LIST));
      var fronted = new HashMap<String, Boolean>();
      for (var card : cards) fronted.put(card.id(), Boolean.TRUE.equals(card.photo().front()));
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry())
        photo(entry.getName(), fronted, zip);
      return cards.stream().map(this::finished).toList();
    }
  }

  private void photo(String name, Map<String, Boolean> fronted, InputStream in) throws IOException {
    String stem = name.endsWith(".jpg") ? name.substring(0, name.length() - 4) : "";
    boolean front = stem.endsWith(FRONT);
    String code = front ? stem.substring(0, stem.length() - FRONT.length()) : stem;
    var wanted = fronted.get(code);
    if (wanted == null || (front && !wanted))
      throw new IllegalArgumentException("unexpected file " + name);
    byte[] jpeg = bytes(in, MAX_PHOTO);
    check(name, jpeg, front);
    String hash = hash(jpeg);
    if ((front ? covers : pictures).putIfAbsent(code, hash) != null)
      throw new IllegalArgumentException("duplicate file " + name);
    store.put(code, hash, jpeg);
  }

  private CatalogCard finished(CatalogCard c) {
    String picture = pictures.get(c.id()), cover = covers.get(c.id());
    if (picture == null || (cover == null && Boolean.TRUE.equals(c.photo().front())))
      throw new IllegalArgumentException("missing photo for " + c.id());
    return new CatalogCard(
        c.id(),
        c.name(),
        c.prefecture(),
        c.line(),
        c.stations(),
        c.lat(),
        c.lon(),
        c.lead(),
        c.body(),
        c.photo(),
        c.print(),
        picture,
        cover);
  }

  private static byte[] bytes(InputStream in, int limit) throws IOException {
    byte[] bytes = in.readNBytes(limit + 1);
    if (bytes.length == 0 || bytes.length > limit) throw new IllegalArgumentException("file size");
    return bytes;
  }

  private static List<CatalogCard> cards(byte[] json) {
    CatalogCard[] cards;
    try {
      cards = JSON.readValue(json, CatalogCard[].class);
    } catch (JacksonException e) {
      throw new IllegalArgumentException("cards.json " + e.getOriginalMessage(), e);
    }
    if (cards.length == 0 || cards.length > MAX_CARDS)
      throw new IllegalArgumentException("number of cards");
    Set<String> seen = new HashSet<>();
    for (var card : cards) {
      if (card == null || card.id() == null || !ID.matcher(card.id()).matches())
        throw new IllegalArgumentException("card id");
      String wrong = card.id().endsWith(FRONT) || !seen.add(card.id()) ? "id" : fault(card);
      if (wrong != null) throw new IllegalArgumentException(card.id() + " " + wrong);
    }
    return List.of(cards);
  }

  private static @Nullable String fault(CatalogCard c) {
    if (!text(c.name(), 14)) return "name";
    if (!text(c.lead(), 28)) return "lead";
    if (!text(c.body(), 80)) return "body";
    if (!text(c.prefecture(), 4)) return "prefecture";
    if (c.line() == null || !LINE.matcher(c.line()).matches()) return "line";
    if (c.stations() == null
        || c.stations().isEmpty()
        || c.stations().size() > 2
        || Set.copyOf(c.stations()).size() != c.stations().size()
        || !c.stations().stream().allMatch(s -> STATION.matcher(s).matches())) return "stations";
    if (!(c.lat() > 20 && c.lat() < 46 && c.lon() > 122 && c.lon() < 154)) return "place";
    if (c.picture() != null || c.cover() != null) return "photo hash";
    var photo = c.photo();
    if (photo == null
        || !text(photo.author(), 60)
        || !text(photo.license(), 30)
        || !link(photo.page())
        || (photo.terms() == null ? !photo.license().equals("Public domain") : !link(photo.terms()))
        || (photo.holder() != null && !text(photo.holder(), 30))) return "photo";
    var print = c.print();
    if (print != null
        && (!text(print.series(), 20) || !text(print.number(), 8) || !text(print.title(), 30)))
      return "print";
    return null;
  }

  private static boolean text(@Nullable String text, int limit) {
    return text != null
        && !text.isBlank()
        && GRAPHEME.matcher(text).results().limit(limit + 1L).count() <= limit;
  }

  private static boolean link(@Nullable String text) {
    if (text == null || text.length() > 500) return false;
    try {
      var link = new URI(text);
      return "https".equals(link.getScheme()) && link.getHost() != null;
    } catch (URISyntaxException e) {
      return false;
    }
  }

  private static void check(String name, byte[] jpeg, boolean front) {
    var reader = ImageIO.getImageReadersByFormatName("JPEG").next();
    try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(jpeg))) {
      reader.setInput(input, true, true);
      reader.addIIOReadWarningListener(
          (source, warning) -> {
            throw new IllegalArgumentException("damaged photo " + name);
          });
      int width = reader.getWidth(0), height = reader.getHeight(0);
      double shape = (double) width / height;
      if ((long) width * height > MAX_PIXELS || (front && (shape < 0.45 || shape > 0.475)))
        throw new IllegalArgumentException("photo size " + name);
      reader.read(0);
    } catch (IOException e) {
      throw new IllegalArgumentException("damaged photo " + name, e);
    } finally {
      reader.dispose();
    }
  }

  private static String hash(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
