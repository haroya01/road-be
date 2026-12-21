package com.haroya.road.note;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.random.RandomGenerator;

final class CardUpload {
  private static final int MAX_BACK_PHOTOS = 12;
  private static final int MAX_META_BYTES = 65_536;

  static final class Part {
    final String name;
    final byte[] bytes;

    Part(String name, byte[] bytes) {
      this.name = name;
      this.bytes = bytes;
    }
  }

  final CardMeta meta;
  final byte[] image;
  final byte[] thumb;
  final List<byte[]> backPhotos;

  private CardUpload(CardMeta meta, byte[] image, byte[] thumb, List<byte[]> backPhotos) {
    this.meta = meta;
    this.image = image;
    this.thumb = thumb;
    this.backPhotos = backPhotos;
  }

  static CardUpload prepare(List<Part> parts, Clock clock, RandomGenerator random) {
    if (parts.size() > MAX_BACK_PHOTOS + 2) throw new IllegalArgumentException("too many parts");
    byte[] meta = null;
    byte[] image = null;
    var backs = new ArrayList<byte[]>();
    for (Part part : parts) {
      int limit = part.name.equals("meta") ? MAX_META_BYTES : CardImage.MAX_BYTES;
      if (part.bytes.length == 0 || part.bytes.length > limit)
        throw new IllegalArgumentException("invalid part size");
      switch (part.name) {
        case "meta" -> {
          if (meta != null) throw new IllegalArgumentException("duplicate meta");
          meta = part.bytes;
        }
        case "image" -> {
          if (image != null) throw new IllegalArgumentException("duplicate image");
          image = part.bytes;
        }
        case "backPhotos" -> backs.add(part.bytes);
        default -> throw new IllegalArgumentException("unknown part");
      }
    }
    if (meta == null || image == null) throw new IllegalArgumentException("missing card part");
    CardMeta validated = CardMeta.parse(meta, backs.size(), clock, random);
    CardImage front = CardImage.decode(image);
    return new CardUpload(
        validated,
        front.jpeg(),
        front.thumbnail(),
        backs.stream().map(bytes -> CardImage.decode(bytes).jpeg()).toList());
  }
}
