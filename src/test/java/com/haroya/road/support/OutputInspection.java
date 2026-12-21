package com.haroya.road.support;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.haroya.road.common.logging.EncodedEvent;
import java.net.URLEncoder;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class OutputInspection {
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();
  private static final Pattern UNICODE = Pattern.compile("\\\\u([0-9a-fA-F]{4})");
  private static final Map<String, Pattern> RULES =
      Map.of(
          "generated-password", Pattern.compile("(?i)generated security password"),
          "bearer", Pattern.compile("(?i)bearer\\s"),
          "consumer-key", Pattern.compile("(?i)acl(:|%3a)consumerKey"),
          "jdbc", Pattern.compile("(?i)jdbc:[a-z0-9_-]+:"),
          "duplicate-entry", Pattern.compile("(?i)duplicate entry"),
          "marker", markers());

  private static Pattern markers() {
    var forms = new HashSet<String>();
    for (var marker :
        List.of("private-note", "note-spam", "note-abuse", "test-only", "GPS!", "log/표식+")) {
      forms.add(Pattern.quote(marker));
      var encoded = URLEncoder.encode(marker, UTF_8);
      forms.add("(?i:" + Pattern.quote(encoded) + ")");
      for (var encoder : List.of(Base64.getEncoder(), Base64.getUrlEncoder())) {
        forms.add(Pattern.quote(encoder.withoutPadding().encodeToString(marker.getBytes(UTF_8))));
      }
    }
    return Pattern.compile(String.join("|", forms));
  }

  private final Map<String, Integer> errors = new TreeMap<>();
  private final Line stdout = new Line();
  private final Line stderr = new Line();
  private int lines, other, ready, jdbcWarnings, requests;

  private final class Line {
    final StringBuilder text = new StringBuilder();
    boolean overflow;

    void accept(String part) {
      for (int i = 0; i < part.length(); i++) {
        char c = part.charAt(i);
        if (c == '\n' || c == '\r') flush();
        else if (text.length() < 8192) text.append(c);
        else overflow = true;
      }
    }

    void flush() {
      if (overflow) fail("long-line");
      else if (!text.isEmpty()) inspect(text.toString());
      overflow = false;
      text.setLength(0);
    }
  }

  public synchronized void accept(boolean error, String part) {
    (error ? stderr : stdout).accept(part);
  }

  public synchronized void finish(boolean requireReady, boolean requireJdbc) {
    stdout.flush();
    stderr.flush();
    if (requireReady && ready == 0) fail("missing-ready");
    if (requireJdbc && jdbcWarnings == 0) fail("missing-jdbc-warning");
  }

  public int lines() {
    return lines;
  }

  public Map<String, Integer> violations() {
    return Map.copyOf(errors);
  }

  public String summary() {
    return "Output inspection: lines="
        + lines
        + " other="
        + other
        + " ready="
        + ready
        + " jdbcWarnings="
        + jdbcWarnings
        + " requests="
        + requests
        + " violations="
        + errors;
  }

  private void fail(String rule) {
    errors.merge(rule, 1, Integer::sum);
  }

  private void inspect(String line) {
    lines++;
    var hits = new HashSet<String>();
    scan(line, hits);
    if (line.stripLeading().startsWith("{")) {
      try {
        var node = JSON.readTree(line);
        scanJson(node, hits);
        if (!EncodedEvent.valid(node)) fail("schema");
        else
          switch (node.get("event").asString()) {
            case "http.request" -> {
              requests++;
              if (node.has("sql_unknown")) fail("sql-unknown");
            }
            case "app.ready" -> ready++;
            case "framework.warn" -> {
              if (node.get("source").asString().equals("org.hibernate.orm.jdbc.error"))
                jdbcWarnings++;
            }
            case "log.health" -> fail("rejected");
          }
      } catch (RuntimeException ex) {
        fail("schema");
      }
    } else other++;
    hits.forEach(this::fail);
  }

  private static void scanJson(JsonNode node, Set<String> hits) {
    if (node.isObject())
      node.properties()
          .forEach(
              e -> {
                scan(e.getKey(), hits);
                scanJson(e.getValue(), hits);
              });
    else if (node.isArray()) node.forEach(child -> scanJson(child, hits));
    else if (node.isString()) scan(node.asString(), hits);
  }

  private static void scan(String value, Set<String> hits) {
    String decoded =
        UNICODE
            .matcher(value)
            .replaceAll(
                m ->
                    java.util.regex.Matcher.quoteReplacement(
                        Character.toString(Integer.parseInt(m.group(1), 16))))
            .replace("\\/", "/");
    RULES.forEach(
        (name, pattern) -> {
          if (pattern.matcher(decoded).find()) hits.add(name);
        });
  }
}
