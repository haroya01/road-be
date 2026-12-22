package com.haroya.road.odpt;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Locale;

record StationInput(InstantSource clock, Instant end, String storageHost, Connector connector) {
  static final List<String> KINDS = List.of("Station", "PassengerSurvey", "StationTimetable");

  interface Connector {
    HttpURLConnection open(URI uri) throws IOException;
  }

  Path download(Path dir, boolean challenge, String kind, String key) throws IOException {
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
      if (Files.isRegularFile(file) && Files.isRegularFile(validator)) {
        var lines = Files.readAllLines(validator);
        if (lines.size() == 2
            && lines.getLast().equals(Long.toString(Files.size(file)))
            && safe(lines.getFirst(), key)) etag = lines.getFirst();
      }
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
          if (status == 304 && etag != null) return file;
          if (status != 200) throw new IOException();
          String next = connection.getHeaderField("ETag");
          if (etag != null && etag.equals(next)) return file;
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
          Files.deleteIfExists(validator);
          Files.move(
              part, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
          if (safe(next, key)) Files.writeString(validator, next + "\n" + length);
          return file;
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
