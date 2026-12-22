package com.haroya.road.odpt;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.InstantSource;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

record StationInput(InstantSource clock, Instant end, String storageHost, Connector connector) {
  static final List<String> KINDS = List.of("Station", "PassengerSurvey", "StationTimetable");

  interface Connector {
    HttpURLConnection open(URI uri) throws IOException;
  }

  record Download(Path file, Instant fetched) {}

  Download stored(Path dir, String kind) throws IOException {
    Path file = dir.resolve(kind + ".json");
    var receipt = receipt(file, dir.resolve(kind + ".etag"));
    try {
      return new Download(file, receipt.size() == 3 ? Instant.parse(receipt.getLast()) : null);
    } catch (DateTimeParseException unreadable) {
      return new Download(file, null);
    }
  }

  Download download(Path dir, boolean challenge, String kind, String key) throws IOException {
    if (!KINDS.contains(kind)) throw new IllegalArgumentException();
    check(challenge);
    if (!key.matches("[A-Za-z0-9]{16,128}"))
      throw new IllegalStateException("Missing ODPT credential");
    Path file = dir.resolve(kind + ".json");
    Path validator = dir.resolve(kind + ".etag");
    Path part = dir.resolve(kind + ".part");
    String host = challenge ? "api-challenge.odpt.org" : "api.odpt.org";
    URI uri =
        URI.create("https://" + host + "/api/v4/odpt:" + kind + ".json?acl:consumerKey=" + key);
    try {
      String etag = null;
      var receipt = receipt(file, validator);
      if (!receipt.isEmpty() && safe(receipt.getFirst(), key)) etag = receipt.getFirst();
      for (int hop = 0; hop <= 1; hop++) {
        check(challenge);
        var connection = connector.open(uri);
        try {
          connection.setInstanceFollowRedirects(false);
          connection.setUseCaches(false);
          connection.setConnectTimeout(5000);
          connection.setReadTimeout(30000);
          if (etag != null) connection.setRequestProperty("If-None-Match", etag);
          int status = connection.getResponseCode();
          if (status == 302 && hop == 0) {
            uri = target(connection.getHeaderField("Location"), key);
            continue;
          }
          if (status == 304 && etag != null) return keep(file, validator, etag, now());
          if (status != 200) throw new IOException();
          String next = connection.getHeaderField("ETag");
          if (etag != null && etag.equals(next)) return keep(file, validator, etag, now());
          long length = connection.getContentLengthLong();
          if (length < 2) throw new IOException();
          try (var in = connection.getInputStream();
              var out = Files.newOutputStream(part)) {
            byte[] buffer = new byte[65536];
            long total = 0;
            String tail = "";
            int n;
            while ((n = in.read(buffer)) != -1) {
              check(challenge);
              total += n;
              if (total > length) throw new IOException();
              String window =
                  tail + new String(buffer, 0, n, java.nio.charset.StandardCharsets.ISO_8859_1);
              if (window.contains(key)) throw new IOException();
              tail = window.substring(Math.max(0, window.length() - key.length() + 1));
              out.write(buffer, 0, n);
            }
            if (total != length) throw new IOException();
          }
          var fetched = now();
          Files.deleteIfExists(validator);
          Files.move(
              part, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
          return safe(next, key)
              ? keep(file, validator, next, fetched)
              : new Download(file, fetched);
        } finally {
          connection.disconnect();
        }
      }
      throw new IOException();
    } catch (IOException | RuntimeException failure) {
      throw new IOException("Station file unavailable: " + kind);
    } finally {
      Files.deleteIfExists(part);
    }
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.SECONDS);
  }

  private static Download keep(Path file, Path validator, String tag, Instant fetched)
      throws IOException {
    Files.writeString(validator, tag + "\n" + Files.size(file) + "\n" + fetched);
    return new Download(file, fetched);
  }

  private static List<String> receipt(Path file, Path validator) throws IOException {
    if (!Files.isRegularFile(file) || !Files.isRegularFile(validator)) return List.of();
    var lines = Files.readAllLines(validator);
    boolean matches =
        (lines.size() == 2 || lines.size() == 3)
            && lines.get(1).equals(Long.toString(Files.size(file)));
    return matches ? lines : List.of();
  }

  private void check(boolean challenge) {
    if (challenge && !clock.instant().isBefore(end))
      throw new IllegalStateException("Station import expired");
  }

  private static boolean safe(String tag, String key) {
    return tag != null && !tag.contains(key) && tag.matches("(?:W/)?\"[a-zA-Z0-9._-]{1,200}\"");
  }

  private URI target(String location, String key) throws IOException {
    URI uri = URI.create(location);
    String host = uri.getHost();
    if (!"https".equalsIgnoreCase(uri.getScheme())
        || host == null
        || uri.getRawUserInfo() != null
        || uri.getFragment() != null
        || (uri.getPort() != -1 && uri.getPort() != 443)
        || !(host.toLowerCase(Locale.ROOT).endsWith(".odpt.org")
            || host.equalsIgnoreCase(storageHost))
        || uri.getPath().contains(key)
        || location.contains(key)
        || (uri.getQuery() != null
            && (uri.getQuery().contains(key)
                || uri.getQuery().toLowerCase(Locale.ROOT).contains("consumerkey"))))
      throw new IOException();
    return uri;
  }
}
