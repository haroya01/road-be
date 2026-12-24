package com.haroya.road.catalog.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

public record CatalogCard(
    String id,
    String name,
    String prefecture,
    String line,
    List<String> stations,
    double lat,
    double lon,
    String lead,
    String body,
    Photo photo,
    @Nullable Print print,
    @Nullable String picture,
    @Nullable String cover) {

  public record Photo(
      String author,
      String license,
      String page,
      @Nullable String terms,
      @Nullable Boolean front,
      @Nullable String holder) {}

  public record Print(String series, String number, String title) {}
}
