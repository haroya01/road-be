package com.haroya.road.catalog.api;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

public interface CardCatalog {
  record Entry(@Nullable CatalogCard draft, @Nullable CatalogCard live, LocalDateTime changedAt) {}

  List<Entry> entries();

  List<String> load(InputStream bundle) throws IOException;

  int publish(List<String> codes);

  int withdraw(List<String> codes);

  int discard(List<String> codes);

  Optional<byte[]> photo(String code, String hash);
}
