package com.haroya.road.note;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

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

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  byte[] requestHash(UUID author) {
    return sha256().digest((author + ":" + meta.requestId()).getBytes(StandardCharsets.US_ASCII));
  }

  byte[] fingerprint(JsonMapper json) {
    var hash = sha256();
    update(hash, json.writeValueAsBytes(meta));
    update(hash, image);
    for (byte[] photo : backPhotos) update(hash, photo);
    return hash.digest();
  }

  private static void update(MessageDigest hash, byte[] data) {
    hash.update(ByteBuffer.allocate(Integer.BYTES).putInt(data.length).array());
    hash.update(data);
  }

  static CardUpload prepare(List<Part> parts) {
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
    CardMeta validated = CardMeta.parse(meta, backs.size());
    CardImage front = CardImage.decode(image);
    return new CardUpload(
        validated,
        front.jpeg(),
        front.thumbnail(),
        backs.stream().map(bytes -> CardImage.decode(bytes).jpeg()).toList());
  }
}
