package com.haroya.road.note;

import com.haroya.road.note.CardImageStore.Photo;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

record SharedCard(
    long id,
    String status,
    Instant publishAt,
    boolean hidden,
    String kind,
    String setLabel,
    List<String> stationIds,
    String message,
    URI thumbUrl,
    URI imageUrl,
    List<URI> backPhotoUrls,
    long likeCount) {
  record Row(
      long id,
      String kind,
      String setLabel,
      String stationId,
      String secondStationId,
      String message,
      LocalDateTime publishAt,
      boolean hidden) {}

  static SharedCard of(Row row, List<Photo> photos, long likeCount, Instant now) {
    var receipt = new Card.Publication(row.id(), row.publishAt(), row.hidden()).receipt(now);
    return new SharedCard(
        row.id(),
        receipt.status(),
        receipt.publishAt(),
        row.hidden(),
        row.kind(),
        row.setLabel(),
        Stream.of(row.stationId(), row.secondStationId()).filter(Objects::nonNull).toList(),
        row.message(),
        photo(photos, "thumb"),
        photo(photos, "front"),
        photos.stream().filter(p -> p.role().equals("back")).map(Photo::url).toList(),
        likeCount);
  }

  private static URI photo(List<Photo> photos, String role) {
    return photos.stream()
        .filter(p -> p.role().equals(role))
        .map(Photo::url)
        .findFirst()
        .orElse(null);
  }
}
